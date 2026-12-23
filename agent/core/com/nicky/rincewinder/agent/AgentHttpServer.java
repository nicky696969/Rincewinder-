package com.nicky.rincewinder.agent;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimální HTTP/1.1 server (jen GET, Range, Connection: close) pro sondu F0b.
 * Čistá Java bez Androidu: na těle běží pod uid aplikace, takže vidí kartu.
 * Endpointy: /ping /status /ls /file /md5 /thumbs /thumb; s klíčem k: /rm-token /rm (POST) /settime (POST) /autopoweroff (POST) /probe /wakelock /stop.
 * Maže jen soubor v DCIM s platným tokenem a nezměněnou velikostí+mtime; jinak jen čte. Cesty jsou omezené na kořen karty.
 *
 * Ochrana proti zahlcení (0.3): pevný počet vláken a pruhy podle zdroje. Co čte kartu, projde jen
 * pruhem s omezeným souběhem a krátkou frontou; co se nevejde, dostane hned 503 + Retry-After.
 * Karta FuFsys vrací EBUSY při mnoha souběžně otevřených souborech (Doloženo 8. 11. 2026, ~15 dotazů).
 * Hromadné čtení 2 (stažení souboru + MD5 jiného souboru se překrývají, ověření pak přidá jen ~35 % času,
 * F0B_STAV), interaktivní 1 (náhledy a malé Range nečekají za staženími ARW) → nejvýš 3 otevřené soubory.
 * Ping, status a ls pruh nemají, takže odpoví i při plné zátěži.
 */
public final class AgentHttpServer {

    /** Zdroj údajů o zařízení a akce závislé na Androidu. */
    public interface Hooks {
        /** Doplní do /status údaje zařízení (ip, mac, baterie, wifi, ...). */
        void fillStatus(Json j);

        String probe(boolean lens);

        String wakelock(String mode);

        void stop();

        /** Schopnosti zápisu do těla oddělené čárkou (`settime`, `autopoweroff`); prázdné = žádné (PC, starší Sony API). */
        String caps();

        /** Nastaví hodiny těla na [ms] (epoch). Vrací text začínající `OK`, jinak `ERR …`. */
        String setTime(long ms);

        /** Nastaví čas do automatického vypnutí (hodnota z nabídky Sony API). Vrací `OK …` nebo `ERR …`. */
        String setAutoPowerOff(int value);
    }

    /** Jednorázový token pro smazání: vázaný na cestu, velikost a mtime (ZADANI_F1 §4). */
    private static final class Token {
        final String path; final long size; final long mtime; final long expiresAtMs;
        Token(String p, long s, long m, long e) { path = p; size = s; mtime = m; expiresAtMs = e; }
    }

    /**
     * Pruh = zdroj s omezeným souběhem: nejvýš [permits] běží, nejvýš [maxWaiting] čeká ve frontě (spravedlivě,
     * v pořadí příchodu) do termínu, ostatní se odmítnou hned. Uvolněné místo dostane další čekající okamžitě.
     */
    static final class Lane {
        final String name;
        final int permits;
        final int maxWaiting;
        private final Semaphore sem;
        private final AtomicInteger waiting = new AtomicInteger();
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private final AtomicLong served = new AtomicLong();
        private final AtomicLong rejected = new AtomicLong();

        Lane(String name, int permits, int maxWaiting) {
            this.name = name;
            this.permits = permits;
            this.maxWaiting = maxWaiting;
            this.sem = new Semaphore(permits, true);
        }

        /** @return true = vstoupil (pak vždy [leave]), false = plno nebo vypršel termín [deadlineNs] (System.nanoTime). */
        boolean enter(long deadlineNs) throws InterruptedException {
            if (!sem.tryAcquire(0, TimeUnit.NANOSECONDS)) {   // tryAcquire s časem respektuje frontu (férově)
                if (waiting.incrementAndGet() > maxWaiting) {
                    waiting.decrementAndGet();
                    rejected.incrementAndGet();
                    return false;
                }
                try {
                    long left = deadlineNs - System.nanoTime();
                    if (left <= 0 || !sem.tryAcquire(left, TimeUnit.NANOSECONDS)) {
                        rejected.incrementAndGet();
                        return false;
                    }
                } finally {
                    waiting.decrementAndGet();
                }
            }
            int a = active.incrementAndGet();
            for (;;) {
                int p = peak.get();
                if (a <= p || peak.compareAndSet(p, a)) break;
            }
            served.incrementAndGet();
            return true;
        }

        void leave() {
            active.decrementAndGet();
            sem.release();
        }

        int active() { return active.get(); }
        int waiting() { return waiting.get(); }
        int peak() { return peak.get(); }
        long served() { return served.get(); }
        long rejected() { return rejected.get(); }
    }

    /** Pracovních vláken celkem: fronty pruhů (2+2 hromadné, 2 MD5, 1+4 interaktivní, 1 sonda) + rezerva na ping/status/ls. */
    static final int MAX_THREADS = 16;
    /** Nejdelší čekání ve frontě pruhu. Musí být kratší než readTimeout Pixelu (30 s), jinak klient vzdá dřív, než dostane 503. */
    static final long QUEUE_WAIT_MS = 20_000;
    /** Range do této velikosti jde interaktivním pruhem (hlavička ARW pro orientaci, náhledy), větší hromadným. */
    static final long SMALL_RANGE_BYTES = 1024 * 1024;
    /** Retry-After při 503 v sekundách. */
    static final int RETRY_AFTER_S = 1;
    /**
     * Termín fronty pro MD5 je kratší: čekání + výpočet se musí vejít do readTimeoutu Pixelu (30 s). Výpočet 49 MB
     * ARW trvá ~7 s při 7,2 MB/s (F0b), při souběhu se stahováním odhadem až ~14 s → 12 s fronty (Odhad).
     */
    static final long MD5_QUEUE_WAIT_MS = 12_000;

    /** Hlídač zápisu: přenos bez postupu déle než stallMs se zavře (kontrola každých watchdogMs). Testy je zkracují. */
    long stallMs = 30_000;
    long watchdogMs = 5_000;
    private final ConcurrentHashMap<Socket, AtomicLong> writing = new ConcurrentHashMap<Socket, AtomicLong>();
    private final AtomicLong stalled = new AtomicLong();
    private static final ThreadLocal<Socket> CUR_SOCKET = new ThreadLocal<Socket>();
    private Thread watchdog;

    final Lane laneBulk = new Lane("bulk", 2, 2);
    final Lane laneMd5 = new Lane("md5", 1, 2);
    final Lane laneInteractive = new Lane("interactive", 1, 4);
    /** /probe sahá na API kamery: jeden naráz, souběžný dotaz se odmítne. */
    final Lane laneProbe = new Lane("probe", 1, 0);
    private final AtomicLong rejectedPool = new AtomicLong();
    private final AtomicLong md5Joined = new AtomicLong();
    private final AtomicLong md5Computed = new AtomicLong();
    /** Běžící výpočty MD5: druhý dotaz na stejný soubor počká na výsledek prvního, nepočítá znovu. */
    private final ConcurrentHashMap<String, FutureTask<String>> md5Inflight = new ConcurrentHashMap<String, FutureTask<String>>();
    /** Jeden 64kB buffer na vlákno místo nového pole na každý požadavek (GC na Dalviku brzdí). */
    private static final ThreadLocal<byte[]> BUF = new ThreadLocal<byte[]>() {
        @Override protected byte[] initialValue() { return new byte[65536]; }
    };

    private static final long TOKEN_TTL_MS = 60_000;
    private static final int MD5_CACHE_MAX = 2000;

    private final int port;
    private final File root;
    private final Sink log;
    private final Hooks hooks;
    private final String version;
    /** Sdílený klíč z QR (`&k=`); null = mazání a ladicí endpointy vypnuté. */
    private final String secret;
    private final Map<String, Token> tokens = new HashMap<String, Token>();
    private final LinkedHashMap<String, String> md5Cache = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > MD5_CACHE_MAX; }
    };
    private final java.security.SecureRandom rnd = new java.security.SecureRandom();
    private final Transfer transfer = new Transfer();
    private final AtomicInteger activeClients = new AtomicInteger();
    private final long startNano = System.nanoTime(); // monotónně: hodiny těla po startu skáčou (1970 → 2026)
    private ServerSocket server;
    private ThreadPoolExecutor pool;
    private volatile boolean running;
    private volatile long lastRequestMs;
    private volatile String lastClient = "";

    public AgentHttpServer(int port, File root, String version, Sink log, Hooks hooks, String secret) {
        this.port = port;
        this.root = root;
        this.version = version;
        this.log = log;
        this.hooks = hooks;
        this.secret = (secret == null || secret.length() == 0) ? null : secret;
    }

    public Transfer transfer() {
        return transfer;
    }

    public int activeClients() {
        return activeClients.get();
    }

    public long lastRequestMs() {
        return lastRequestMs;
    }

    public int port() {
        return server != null ? server.getLocalPort() : port;
    }

    public void start() throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        // Pevný strop vláken, bez fronty před nimi: když jsou všechna obsazená, execute() vyhodí
        // RejectedExecutionException a accept vlákno odpoví 503 samo. Nečinná vlákna po 30 s skončí.
        final AtomicInteger seq = new AtomicInteger();
        pool = new ThreadPoolExecutor(MAX_THREADS, MAX_THREADS, 30, TimeUnit.SECONDS,
                new SynchronousQueue<Runnable>(), new ThreadFactory() {
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "agent-w" + seq.incrementAndGet());
                        t.setDaemon(true);
                        // Pod normální prioritou: systém a ovládání těla mají přednost. Na Dalviku priorita 4
                        // odpovídá nice 10 = THREAD_PRIORITY_BACKGROUND (Odvozeno z tabulky Dalviku, neměřeno).
                        t.setPriority(4);
                        return t;
                    }
                });
        pool.allowCoreThreadTimeOut(true);
        running = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                acceptLoop();
            }
        }, "agent-accept");
        t.setDaemon(true);
        t.start();
        watchdog = new Thread(new Runnable() {
            public void run() {
                watchLoop();
            }
        }, "agent-hlidac");
        watchdog.setDaemon(true);
        watchdog.start();
        log.log("HTTP server start port=" + server.getLocalPort() + " root=" + root);
    }

    public void stop() {
        running = false;
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException ignored) {
        }
        if (pool != null) {
            pool.shutdownNow();
        }
        if (watchdog != null) {
            watchdog.interrupt();
        }
        log.log("HTTP server stop");
    }

    /**
     * Hlídač zápisu: write() na socketu nemá timeout (setSoTimeout platí jen pro čtení). Když klient zmizí
     * uprostřed přenosu (Pixel ztratí Wi-Fi), vlákno by viselo v zápisu, dokud spojení nevzdá jádro (minuty),
     * a drželo by místo v pruhu. Přenos, který [stallMs] nepostoupil, hlídač zavře; write pak skončí výjimkou
     * a pruh se uvolní. Stejnou dobu čeká na data Pixel (readTimeout 30 s).
     */
    private void watchLoop() {
        while (running) {
            try {
                Thread.sleep(watchdogMs);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.nanoTime();
            for (Map.Entry<Socket, AtomicLong> e : writing.entrySet()) {
                long idleMs = (now - e.getValue().get()) / 1000000L;
                if (idleMs > stallMs && writing.remove(e.getKey(), e.getValue())) {
                    stalled.incrementAndGet();
                    log.log("zápis stojí " + idleMs + " ms, spojení zavřeno " + e.getKey().getRemoteSocketAddress());
                    try {
                        e.getKey().close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                try {
                    pool.execute(new Runnable() {
                        public void run() {
                            activeClients.incrementAndGet();
                            CUR_SOCKET.set(s);
                            try {
                                handle(s);
                            } catch (Throwable t) {
                                log.log("handle: " + t);
                            } finally {
                                CUR_SOCKET.remove();
                                activeClients.decrementAndGet();
                                try {
                                    s.close();
                                } catch (IOException ignored) {
                                }
                            }
                        }
                    });
                } catch (RejectedExecutionException full) {
                    rejectedPool.incrementAndGet();
                    refuseQuick(s);
                }
            } catch (IOException e) {
                if (running) {
                    log.log("accept: " + e);
                }
            }
        }
    }

    /**
     * Všechna vlákna obsazená: odpověď 503 přímo z accept vlákna. Hlavičku požadavku nejdřív přečte (nejvýš 1 s),
     * jinak by zavření spojení s nepřečtenými daty poslalo RST a klient by místo 503 viděl přerušené spojení.
     */
    private void refuseQuick(Socket s) {
        try {
            s.setSoTimeout(1000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 1024);
            for (int i = 0; i < 66; i++) {
                String l = readLine(in);
                if (l == null || l.length() == 0) break;
            }
            busy(s.getOutputStream(), "pool");
        } catch (IOException ignored) {
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    // ---- požadavek ----

    private void handle(Socket s) throws IOException {
        s.setSoTimeout(30000);
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
        OutputStream out = s.getOutputStream();
        String reqLine = readLine(in);
        if (reqLine == null || reqLine.length() == 0) {
            return;
        }
        Map<String, String> headers = new HashMap<String, String>();
        for (int i = 0; i < 64; i++) {
            String h = readLine(in);
            if (h == null || h.length() == 0) {
                break;
            }
            int c = h.indexOf(':');
            if (c > 0) {
                headers.put(h.substring(0, c).trim().toLowerCase(), h.substring(c + 1).trim());
            }
        }
        lastRequestMs = System.currentTimeMillis();
        lastClient = String.valueOf(s.getRemoteSocketAddress());
        String[] parts = reqLine.split(" ");
        if (parts.length < 2) {
            text(out, 400, "bad request\n");
            return;
        }
        String method = parts[0];
        if (!method.equals("GET") && !method.equals("HEAD") && !method.equals("POST")) {
            text(out, 405, "jen GET/POST\n");
            return;
        }
        if (method.equals("POST")) {
            long cl = 0;
            try { cl = Long.parseLong(headers.get("content-length")); } catch (Exception ignored) { }
            while (cl > 0) { long skipped = in.skip(cl); if (skipped <= 0) break; cl -= skipped; }
        }
        String target = parts[1];
        String path = target;
        Map<String, String> q = new HashMap<String, String>();
        int qi = target.indexOf('?');
        if (qi >= 0) {
            path = target.substring(0, qi);
            for (String kv : target.substring(qi + 1).split("&")) {
                if (kv.length() == 0) {
                    continue;
                }
                int e = kv.indexOf('=');
                String k = e < 0 ? kv : kv.substring(0, e);
                String v = e < 0 ? "" : kv.substring(e + 1);
                q.put(dec(k), dec(v));
            }
        }
        boolean head = method.equals("HEAD");
        try {
            route(method, path, q, headers, out, head);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            log.log("route " + path + ": " + t);
            text(out, 500, "chyba: " + t + "\n");
        }
    }

    private void route(String method, String path, Map<String, String> q, Map<String, String> headers,
                       OutputStream out, boolean head) throws IOException {
        if (method.equals("POST") && !path.equals("/rm") && !path.equals("/settime") && !path.equals("/autopoweroff")) {
            text(out, 405, "POST jen na /rm, /settime, /autopoweroff\n");
            return;
        }
        if (path.equals("/rm-token")) {
            if (authorized(q, out)) rmToken(out, q);
        } else if (path.equals("/rm")) {
            if (!method.equals("POST")) text(out, 405, "jen POST\n");
            else if (authorized(q, out)) rm(out, q);
        } else if (path.equals("/settime")) {
            if (!method.equals("POST")) text(out, 405, "jen POST\n");
            else if (authorized(q, out)) setTime(out, q);
        } else if (path.equals("/autopoweroff")) {
            if (!method.equals("POST")) text(out, 405, "jen POST\n");
            else if (authorized(q, out)) setAutoPowerOff(out, q);
        } else if (path.equals("/ping")) {
            text(out, 200, "ok " + (System.nanoTime() - startNano) / 1000000000L + "\n");
        } else if (path.equals("/status")) {
            text(out, 200, "application/json; charset=utf-8", status());
        } else if (path.equals("/ls")) {
            ls(out, q.get("path"));
        } else if (path.equals("/file")) {
            file(out, q.get("path"), headers.get("range"), head);
        } else if (path.equals("/md5")) {
            md5(out, q.get("path"));
        } else if (path.equals("/thumbs")) {
            thumbs(out, q.get("path"));
        } else if (path.equals("/thumb")) {
            thumb(out, q.get("path"), q.get("min"), head);
        } else if (path.equals("/probe")) {
            if (authorized(q, out) && enterOr503(laneProbe, out)) {
                try {
                    text(out, 200, hooks.probe("1".equals(q.get("lens"))));
                } finally {
                    laneProbe.leave();
                }
            }
        } else if (path.equals("/wakelock")) {
            if (authorized(q, out)) text(out, 200, hooks.wakelock(q.get("mode")) + "\n");
        } else if (path.equals("/stop")) {
            if (authorized(q, out)) {
                text(out, 200, "stopping\n");
                hooks.stop();
            }
        } else {
            text(out, 404, "neznámá cesta: " + path + "\n");
        }
    }

    // ---- endpointy ----

    private String status() {
        Json j = new Json();
        j.str("agentVersion", version);
        j.num("port", port());
        j.bool("serviceRunning", true);
        j.num("uptime", (System.nanoTime() - startNano) / 1000000000L);
        j.num("activeClients", activeClients.get());
        boolean present = root.exists() && root.canRead();
        j.bool("cardPresent", present);
        if (present) {
            j.num("cardFree", root.getUsableSpace());
            j.num("cardTotal", root.getTotalSpace());
        } else {
            j.nul("cardFree");
            j.nul("cardTotal");
        }
        j.str("root", root.getPath());
        long now = System.currentTimeMillis();
        j.num("deviceTimeMs", now);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        j.bool("clockSynced", cal.get(java.util.Calendar.YEAR) >= 2024); // po startu má tělo rok 1970
        j.bool("secured", secret != null);
        j.bool("transferActive", transfer.isActive());
        j.dbl("lastMbps", Math.round(transfer.mbps() * 100) / 100.0);
        j.str("lastClient", lastClient);
        j.str("caps", hooks.caps());
        // 0.3: stav ochrany proti zahlcení (běží / čeká ve frontě / odmítnuto od startu)
        j.num("busyBulk", laneBulk.active());
        j.num("waitBulk", laneBulk.waiting());
        j.num("busyInteractive", laneInteractive.active());
        j.num("waitInteractive", laneInteractive.waiting());
        j.num("busyMd5", laneMd5.active());
        j.num("rejected", rejectedTotal());
        j.num("md5Joined", md5Joined.get());
        j.num("stalled", stalled.get());
        hooks.fillStatus(j);
        return j.end();
    }

    long rejectedTotal() {
        return laneBulk.rejected() + laneMd5.rejected() + laneInteractive.rejected() + laneProbe.rejected()
                + rejectedPool.get();
    }

    long md5Computed() {
        return md5Computed.get();
    }

    long stalled() {
        return stalled.get();
    }

    long md5Joined() {
        return md5Joined.get();
    }

    /** Vstup do pruhu s termínem QUEUE_WAIT_MS; false = klient už dostal 503. */
    private boolean enterOr503(Lane lane, OutputStream out) throws IOException {
        try {
            if (lane.enter(System.nanoTime() + QUEUE_WAIT_MS * 1000000L)) {
                return true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("přerušeno ve frontě " + lane.name);
        }
        busy(out, lane.name);
        return false;
    }

    private void ls(OutputStream out, String p) throws IOException {
        File d = resolve(p);
        if (d == null) {
            text(out, 403, "mimo kořen\n");
            return;
        }
        File[] list = d.listFiles();
        if (list == null) {
            text(out, 404, "není složka nebo nejde číst\n");
            return;
        }
        Arrays.sort(list, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.length; i++) {
            File f = list[i];
            sb.append(f.getName()).append(';').append(f.isDirectory() ? 0 : f.length()).append(';')
                    .append(f.lastModified()).append(';').append(f.isDirectory() ? 'd' : 'f').append('\n');
        }
        text(out, 200, sb.toString());
    }

    private void file(OutputStream out, String p, String range, boolean head) throws IOException {
        File f = resolve(p);
        if (f == null) {
            text(out, 403, "mimo kořen\n");
            return;
        }
        if (!f.isFile()) {
            text(out, 404, "není soubor\n");
            return;
        }
        long len = f.length();
        long from = 0;
        long to = len - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String r = range.substring(6).trim();
            int dash = r.indexOf('-');
            try {
                if (dash == 0) {
                    long n = Long.parseLong(r.substring(1));
                    from = Math.max(0, len - n);
                } else if (dash > 0) {
                    from = Long.parseLong(r.substring(0, dash));
                    if (dash < r.length() - 1) {
                        to = Math.min(len - 1, Long.parseLong(r.substring(dash + 1)));
                    }
                }
                partial = true;
            } catch (NumberFormatException e) {
                partial = false;
            }
            if (partial && (from > to || from >= len)) {
                header(out, 416, "text/plain", 0, "Content-Range: bytes */" + len + "\r\n");
                return;
            }
        }
        long count = to - from + 1;
        String extra = "Accept-Ranges: bytes\r\n"
                + (partial ? "Content-Range: bytes " + from + "-" + to + "/" + len + "\r\n" : "");
        if (head) {   // HEAD kartu nečte, pruh nepotřebuje
            header(out, partial ? 206 : 200, "application/octet-stream", count, extra);
            return;
        }
        Lane lane = count <= SMALL_RANGE_BYTES ? laneInteractive : laneBulk;
        if (!enterOr503(lane, out)) {
            return;
        }
        try {
            header(out, partial ? 206 : 200, "application/octet-stream", count, extra);
            stream(out, f, from, count, "file");
        } finally {
            lane.leave();
        }
    }

    private void md5(OutputStream out, String p) throws IOException {
        File f = resolve(p);
        if (f == null) {
            text(out, 403, "mimo kořen\n");
            return;
        }
        if (!f.isFile()) {
            text(out, 404, "není soubor\n");
            return;
        }
        String cacheKey = f.getPath() + ":" + f.length() + ":" + f.lastModified();
        String cached;
        synchronized (md5Cache) { cached = md5Cache.get(cacheKey); }
        if (cached != null) {
            byte[] body = (cached + "\n").getBytes("UTF-8");
            header(out, 200, "text/plain; charset=utf-8", body.length, "X-Elapsed-Ms: 0\r\nX-Bytes: " + f.length() + "\r\nX-Cache: hit\r\n");
            out.write(body);
            out.flush();
            return;
        }
        long t0 = System.currentTimeMillis();
        final File file = f;
        final String key = cacheKey;
        FutureTask<String> mine = new FutureTask<String>(new Callable<String>() {
            public String call() throws Exception {
                return computeMd5(file, key);
            }
        });
        // Sloučení shodných: běží-li už výpočet pro stejný soubor (cesta+velikost+mtime), počkáme na jeho výsledek.
        FutureTask<String> ft = md5Inflight.putIfAbsent(cacheKey, mine);
        String cacheTag = "";
        if (ft == null) {
            ft = mine;
            long deadline = System.nanoTime() + MD5_QUEUE_WAIT_MS * 1000000L;   // jeden termín pro oba pruhy
            boolean inMd5 = false, inBulk = false;
            try {
                // pořadí vždy md5 → bulk (/file bere jen bulk), takže se pruhy nemůžou zablokovat navzájem
                inMd5 = laneMd5.enter(deadline);
                inBulk = inMd5 && laneBulk.enter(deadline);
                if (inBulk) {
                    mine.run();
                } else {
                    mine.cancel(false);   // kdo čeká na náš výsledek, dostane taky 503
                }
            } catch (InterruptedException e) {
                mine.cancel(false);
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("přerušeno ve frontě md5");
            } finally {
                if (inBulk) laneBulk.leave();
                if (inMd5) laneMd5.leave();
                md5Inflight.remove(cacheKey, mine);
            }
        } else {
            md5Joined.incrementAndGet();
            cacheTag = "X-Cache: join\r\n";
        }
        String hex;
        try {
            hex = ft.get(2 * QUEUE_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (CancellationException e) {
            busy(out, "md5");
            return;
        } catch (TimeoutException e) {
            busy(out, "md5");
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("přerušeno při čekání na md5");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof java.security.NoSuchAlgorithmException) {
                text(out, 500, "MD5 není k dispozici\n");
                return;
            }
            if (c instanceof IOException) throw (IOException) c;
            throw new IOException("md5: " + c);
        }
        long ms = System.currentTimeMillis() - t0;
        byte[] body = (hex + "\n").getBytes("UTF-8");
        header(out, 200, "text/plain; charset=utf-8", body.length,
                "X-Elapsed-Ms: " + ms + "\r\nX-Bytes: " + f.length() + "\r\n" + cacheTag);
        out.write(body);
        out.flush();
    }

    /** Spočítá MD5 souboru (volá se jen uvnitř pruhů md5 + bulk) a uloží ho do cache. */
    private String computeMd5(File f, String cacheKey) throws IOException, java.security.NoSuchAlgorithmException {
        long t0 = System.currentTimeMillis();
        md5Computed.incrementAndGet();
        transfer.begin("md5", f.getName(), f.length());
        String hex;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = BUF.get();
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("md5 přerušeno");
                    }
                    md.update(buf, 0, n);
                    transfer.progress(n);
                }
            } finally {
                in.close();
            }
            byte[] d = md.digest();
            char[] hx = "0123456789abcdef".toCharArray();
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < d.length; i++) {
                sb.append(hx[(d[i] >> 4) & 0xF]).append(hx[d[i] & 0xF]);
            }
            hex = sb.toString();
        } finally {
            transfer.end();
        }
        synchronized (md5Cache) { md5Cache.put(cacheKey, hex); }
        log.log("md5 " + f.getName() + " " + f.length() + " B " + (System.currentTimeMillis() - t0) + " ms");
        return hex;
    }

    private void thumbs(OutputStream out, String p) throws IOException {
        File f = resolve(p);
        if (f == null || !f.isFile()) {
            text(out, f == null ? 403 : 404, "není soubor\n");
            return;
        }
        if (!enterOr503(laneInteractive, out)) {
            return;
        }
        try {
            List<ArwThumb.Item> items = ArwThumb.find(f);
            StringBuilder sb = new StringBuilder("offset;length;WxH;ifd\n");
            for (int i = 0; i < items.size(); i++) {
                sb.append(items.get(i)).append('\n');
            }
            text(out, 200, sb.toString());
        } finally {
            laneInteractive.leave();
        }
    }

    private void thumb(OutputStream out, String p, String minStr, boolean head) throws IOException {
        File f = resolve(p);
        if (f == null || !f.isFile()) {
            text(out, f == null ? 403 : 404, "není soubor\n");
            return;
        }
        int min = 0;
        try {
            if (minStr != null) {
                min = Integer.parseInt(minStr);
            }
        } catch (NumberFormatException ignored) {
        }
        if (!enterOr503(laneInteractive, out)) {   // i HEAD: hledání IFD čte kartu
            return;
        }
        try {
            long t0 = System.currentTimeMillis();
            List<ArwThumb.Item> items = ArwThumb.find(f);
            ArwThumb.Item it = ArwThumb.select(items, min);
            if (it == null) {
                text(out, 404, "v souboru není vložený JPEG\n");
                return;
            }
            long findMs = System.currentTimeMillis() - t0;
            header(out, 200, "image/jpeg", it.length, "X-Thumb-Dim: " + it.width + "x" + it.height
                    + "\r\nX-Thumb-Ifd: " + it.ifd + "\r\nX-Find-Ms: " + findMs + "\r\n");
            if (head) {
                return;
            }
            stream(out, f, it.offset, it.length, "thumb");
        } finally {
            laneInteractive.leave();
        }
    }

    // ---- mazání (jen s klíčem, jen DCIM, jen soubor, jen s platným tokenem a nezměněným souborem) ----

    private boolean authorized(Map<String, String> q, OutputStream out) throws IOException {
        if (secret == null) {
            text(out, 403, "endpoint vypnutý (Agent nemá klíč)\n");
            return false;
        }
        String k = q.get("k");
        if (k == null || !constantEquals(k, secret)) {
            text(out, 403, "chybí nebo nesedí klíč k\n");
            return false;
        }
        return true;
    }

    private static boolean constantEquals(String a, String b) {
        if (a.length() != b.length()) return false;
        int r = 0;
        for (int i = 0; i < a.length(); i++) r |= a.charAt(i) ^ b.charAt(i);
        return r == 0;
    }

    private File dcimFile(String p, OutputStream out) throws IOException {
        File f = resolve(p);
        if (f == null) { text(out, 403, "mimo kořen\n"); return null; }
        String dcim = new File(root, "DCIM").getCanonicalPath() + File.separator;
        if (!f.getCanonicalPath().startsWith(dcim)) { text(out, 403, "mazat jde jen v DCIM\n"); return null; }
        if (!f.isFile()) { text(out, 404, "není soubor\n"); return null; }
        return f;
    }

    private void rmToken(OutputStream out, Map<String, String> q) throws IOException {
        String p = q.get("path");
        File f = dcimFile(p, out);
        if (f == null) return;
        long size, mtime;
        try {
            size = Long.parseLong(q.get("size"));
            mtime = Long.parseLong(q.get("mtime"));
        } catch (Exception e) {
            text(out, 400, "chybí size/mtime\n");
            return;
        }
        if (f.length() != size || f.lastModified() != mtime) {
            text(out, 409, "soubor na kartě se liší (size=" + f.length() + " mtime=" + f.lastModified() + ")\n");
            return;
        }
        byte[] b = new byte[12];
        rnd.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xFF));
        String tok = sb.toString();
        long now = System.currentTimeMillis();
        synchronized (tokens) {
            java.util.Iterator<Map.Entry<String, Token>> it = tokens.entrySet().iterator();
            while (it.hasNext()) if (it.next().getValue().expiresAtMs < now) it.remove();
            tokens.put(tok, new Token(f.getCanonicalPath(), size, mtime, now + TOKEN_TTL_MS));
        }
        text(out, 200, tok + "\n");
    }

    private void rm(OutputStream out, Map<String, String> q) throws IOException {
        String p = q.get("path");
        String tok = q.get("token");
        File f = dcimFile(p, out);
        if (f == null) return;
        Token t;
        String canon = f.getCanonicalPath();
        synchronized (tokens) {
            t = tok == null ? null : tokens.get(tok);
            if (t != null && t.path.equals(canon)) tokens.remove(tok); // token se spotřebuje jen pro svůj soubor
        }
        if (t == null || !t.path.equals(canon) || t.expiresAtMs < System.currentTimeMillis()) {
            text(out, 409, "token neplatný, vypršel nebo patří jinému souboru\n");
            return;
        }
        if (f.length() != t.size || f.lastModified() != t.mtime) {
            text(out, 409, "soubor se od vydání tokenu změnil, nemažu\n");
            return;
        }
        boolean ok = f.delete();
        log.log("RM " + f.getName() + " " + t.size + " B " + (ok ? "OK" : "FAIL"));
        if (ok) text(out, 200, "deleted\n"); else text(out, 500, "smazání selhalo\n");
    }

    // ---- nastavení těla (jen s klíčem; zápis dělá až Hooks přes Sony API) ----

    private static final long MIN_TIME_MS = 1700000000000L;  // 2023-11
    private static final long MAX_TIME_MS = 4102444800000L;  // 2100-01-01

    private void setTime(OutputStream out, Map<String, String> q) throws IOException {
        long ms;
        try {
            ms = Long.parseLong(q.get("ms"));
        } catch (Exception e) {
            text(out, 400, "chybí ms (epoch v ms)\n");
            return;
        }
        if (ms < MIN_TIME_MS || ms > MAX_TIME_MS) {
            text(out, 400, "ms mimo rozumný rozsah (2023–2100)\n");
            return;
        }
        if (hooks.caps().indexOf("settime") < 0) {
            text(out, 501, "Agent tuto funkci na tomto těle nemá\n");
            return;
        }
        String r = hooks.setTime(ms);
        log.log("SETTIME " + ms + " -> " + r);
        text(out, r.startsWith("OK") ? 200 : 500, r + "\n");
    }

    private void setAutoPowerOff(OutputStream out, Map<String, String> q) throws IOException {
        int v;
        try {
            v = Integer.parseInt(q.get("value"));
        } catch (Exception e) {
            text(out, 400, "chybí value (hodnota z nabídky Sony API)\n");
            return;
        }
        if (v < 1 || v > 86400) {
            text(out, 400, "value mimo rozsah 1–86400\n");
            return;
        }
        if (hooks.caps().indexOf("autopoweroff") < 0) {
            text(out, 501, "Agent tuto funkci na tomto těle nemá\n");
            return;
        }
        String r = hooks.setAutoPowerOff(v);
        log.log("AUTOPOWEROFF " + v + " -> " + r);
        text(out, r.startsWith("OK") ? 200 : 500, r + "\n");
    }

    // ---- pomocné ----

    private void stream(OutputStream out, File f, long from, long count, String kind) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        transfer.begin(kind, f.getName(), count);
        Socket sock = CUR_SOCKET.get();
        AtomicLong lastWrite = new AtomicLong(System.nanoTime());
        if (sock != null) {
            writing.put(sock, lastWrite);   // hlídač zápisu (watchLoop)
        }
        try {
            r.seek(from);
            byte[] buf = BUF.get();
            long left = count;
            while (left > 0) {
                if (Thread.currentThread().isInterrupted()) {   // stop(): shutdownNow přeruší vlákna
                    throw new InterruptedIOException("přenos přerušen");
                }
                int n = r.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) {
                    break;
                }
                out.write(buf, 0, n);
                lastWrite.set(System.nanoTime());
                transfer.progress(n);
                left -= n;
            }
            out.flush();
        } finally {
            if (sock != null) {
                writing.remove(sock, lastWrite);
            }
            r.close();
            transfer.end();
            if (kind.equals("file")) {
                log.log("file " + f.getName() + " " + count + " B " + String.format("%.2f", transfer.mbps()) + " MB/s");
            }
        }
    }

    /** Cesta relativní ke kořeni, nebo absolutní pod kořenem. Jinak null. */
    private File resolve(String p) throws IOException {
        File f;
        if (p == null || p.length() == 0 || p.equals("/")) {
            f = root;
        } else if (p.startsWith("/")) {
            f = new File(p);
        } else {
            f = new File(root, p);
        }
        String c;
        String r;
        try {
            c = f.getCanonicalPath();
            r = root.getCanonicalPath();
        } catch (IOException e) {
            return null; // neplatná cesta = mimo kořen
        }
        if (c.equals(r) || c.startsWith(r.endsWith(File.separator) ? r : r + File.separator)) {
            return new File(c);
        }
        return null;
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                b.write(c);
            }
            if (b.size() > 8192) {
                throw new IOException("řádek je příliš dlouhý");
            }
        }
        if (c < 0 && b.size() == 0) {
            return null;
        }
        return b.toString("ISO-8859-1");
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 416: return "Range Not Satisfiable";
            case 501: return "Not Implemented";
            case 503: return "Service Unavailable";
            default: return "Error";
        }
    }

    /** 503 se Retry-After: zdroj je plný, klient má chvíli počkat a zkusit znovu (není to chyba souboru). */
    private static void busy(OutputStream out, String what) throws IOException {
        byte[] b = ("zaneprázdněno: " + what + "\n").getBytes("UTF-8");
        header(out, 503, "text/plain; charset=utf-8", b.length,
                "Retry-After: " + RETRY_AFTER_S + "\r\nX-Busy: " + what + "\r\n");
        out.write(b);
        out.flush();
    }

    private static void header(OutputStream out, int code, String type, long len, String extra) throws IOException {
        String h = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + len + "\r\n"
                + (extra == null ? "" : extra)
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes("ISO-8859-1"));
    }

    private static void text(OutputStream out, int code, String body) throws IOException {
        text(out, code, "text/plain; charset=utf-8", body);
    }

    private static void text(OutputStream out, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        header(out, code, type, b.length, null);
        out.write(b);
        out.flush();
    }
}
