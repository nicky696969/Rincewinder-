package com.nicky.rincewinder.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test ochrany Agenta proti zahlcení (0.3), bez závislostí. Je v balíčku Agenta kvůli přístupu k pruhům:
 * test si pruh sám obsadí, takže fronta i odmítnutí jsou deterministické, ne závislé na rychlosti disku.
 * Konec s kódem 1 při jakékoli chybě.
 */
public class LoadTest {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("PASS  " + name); }
        else { fail++; System.out.println("FAIL  " + name + "  — " + detail); }
    }

    static final class Resp {
        int code; byte[] body = new byte[0]; String retryAfter; String busy; String cache; long ms;
    }

    static Resp get(String url, String range) {
        Resp r = new Resp();
        long t0 = System.nanoTime();
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(60000);
            if (range != null) c.setRequestProperty("Range", range);
            r.code = c.getResponseCode();
            r.retryAfter = c.getHeaderField("Retry-After");
            r.busy = c.getHeaderField("X-Busy");
            r.cache = c.getHeaderField("X-Cache");
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while (in != null && (n = in.read(b)) > 0) o.write(b, 0, n);
            r.body = o.toByteArray();
            c.disconnect();
        } catch (Exception e) {
            r.code = -1;
            r.busy = String.valueOf(e);
        }
        r.ms = (System.nanoTime() - t0) / 1000000L;
        return r;
    }

    /** Spustí n dotazů naráz, vrátí odpovědi v pořadí spuštění. */
    static List<Resp> burst(final String url, final String range, int n) throws Exception {
        final List<Resp> out = new ArrayList<Resp>();
        final Resp[] arr = new Resp[n];
        final CountDownLatch go = new CountDownLatch(1);
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            final int k = i;
            ts[i] = new Thread(new Runnable() {
                public void run() {
                    try { go.await(); } catch (InterruptedException e) { return; }
                    arr[k] = get(url, range);
                }
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) t.join();
        for (Resp r : arr) out.add(r);
        return out;
    }

    static String md5hex(byte[] d) throws Exception {
        byte[] h = MessageDigest.getInstance("MD5").digest(d);
        StringBuilder sb = new StringBuilder();
        for (byte x : h) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    static long deadline(long ms) { return System.nanoTime() + ms * 1000000L; }

    public static void main(String[] args) throws Exception {
        laneTests();
        File tmp = Files.createTempDirectory("agentload").toFile();
        byte[] data = new byte[6 * 1024 * 1024 + 7];
        new Random(3).nextBytes(data);
        Files.write(new File(tmp, "big.bin").toPath(), data);
        AgentHttpServer s = new AgentHttpServer(0, tmp, "0.3-load", new Sink() {
            public void log(String l) { }
        }, new Hk(), "test");
        s.stallMs = 1500;      // hlídač zápisu zkrácený pro test (v těle 30 s / 5 s)
        s.watchdogMs = 250;
        s.start();
        String base = "http://127.0.0.1:" + s.port();
        try {
            httpTests(s, base, data, tmp);
        } finally {
            s.stop();
        }
        System.out.println();
        System.out.println("LoadTest: " + pass + " PASS, " + fail + " FAIL");
        System.exit(fail == 0 ? 0 : 1);
    }

    // ---- pruh sám o sobě ----

    static void laneTests() throws Exception {
        final AgentHttpServer.Lane l = new AgentHttpServer.Lane("t", 2, 1);
        check("pruh: 2 místa se obsadí hned", l.enter(deadline(10)) && l.enter(deadline(10)), "");
        // třetí čeká ve frontě, uvolnění ho pustí okamžitě (ne až po termínu)
        final long[] waited = new long[1];
        final boolean[] got = new boolean[1];
        Thread w = new Thread(new Runnable() {
            public void run() {
                long t0 = System.nanoTime();
                try { got[0] = l.enter(deadline(5000)); } catch (InterruptedException e) { }
                waited[0] = (System.nanoTime() - t0) / 1000000L;
            }
        });
        w.start();
        Thread.sleep(150);
        check("pruh: třetí čeká ve frontě", l.waiting() == 1, "waiting=" + l.waiting());
        check("pruh: čtvrtý se při plné frontě odmítne hned", !l.enter(deadline(5000)), "");
        l.leave();
        w.join();
        check("pruh: uvolněné místo dostane čekající hned (≈150 ms, ne 5 s)", got[0] && waited[0] < 1500, waited[0] + " ms");
        l.leave();
        l.leave();
        check("pruh: po uvolnění je prázdný", l.active() == 0, "active=" + l.active());
        check("pruh: špička souběhu = 2", l.peak() == 2, "peak=" + l.peak());
        // termín: místo se neuvolní → false po termínu
        AgentHttpServer.Lane one = new AgentHttpServer.Lane("u", 1, 3);
        one.enter(deadline(10));
        long t0 = System.nanoTime();
        boolean ok = one.enter(deadline(300));
        long ms = (System.nanoTime() - t0) / 1000000L;
        check("pruh: termín vyprší → odmítnutí", !ok && ms >= 250 && ms < 2000, ok + " po " + ms + " ms");
        one.leave();
        check("pruh: čítač odmítnutí", one.rejected() == 1 && l.rejected() == 1, one.rejected() + "/" + l.rejected());
    }

    // ---- HTTP ----

    static void httpTests(AgentHttpServer s, String base, byte[] data, File tmp) throws Exception {
        String fileUrl = base + "/file?path=big.bin";
        Resp r = get(fileUrl, null);
        check("/file celý soubor bez zátěže", r.code == 200 && java.util.Arrays.equals(r.body, data), "code " + r.code);
        r = get(fileUrl, "bytes=0-4095");
        check("/file malý Range (hlavička ARW)", r.code == 206 && r.body.length == 4096, "code " + r.code);
        // jako CoreSelfTest „4 paralelní stažení“: 2 běží, 2 počkají ve frontě, žádné 503
        int all = 0;
        for (Resp x : burst(fileUrl, null, 4)) if (x.code == 200 && java.util.Arrays.equals(x.body, data)) all++;
        check("4 paralelní stažení bez zátěže projdou všechna (fronta, ne 503)", all == 4, all + "/4");

        // 1) interaktivní pruh: 1 místo obsadí test, 4 čekají, ostatní hned 503 + Retry-After
        AgentHttpServer.Lane li = s.laneInteractive;
        li.enter(deadline(10));
        final List<Resp>[] res = new List[1];
        final String rangeUrl = fileUrl;
        Thread t = new Thread(new Runnable() {
            public void run() {
                try { res[0] = burst(rangeUrl, "bytes=0-4095", 9); } catch (Exception e) { }
            }
        });
        t.start();
        Thread.sleep(600);
        int waitingNow = li.waiting();
        Resp ping = get(base + "/ping", null);
        check("ping odpoví i při plném pruhu a frontě", ping.code == 200 && ping.ms < 500, ping.code + " za " + ping.ms + " ms");
        Resp st = get(base + "/status", null);
        String sj = new String(st.body, "UTF-8");
        check("/status hlásí frontu a odmítnutí", sj.contains("\"waitInteractive\":4") && sj.contains("\"busyInteractive\":1")
                && sj.contains("\"rejected\":5"), sj.replaceAll(".*(\"busyBulk.*md5Joined\":\\d+).*", "$1"));
        li.leave();
        t.join();
        int ok200 = 0, busy = 0, other = 0;
        boolean retryOk = true;
        for (Resp x : res[0]) {
            if (x.code == 206 && x.body.length == 4096) ok200++;
            else if (x.code == 503) { busy++; retryOk &= "1".equals(x.retryAfter) && "interactive".equals(x.busy); }
            else other++;
        }
        check("interaktivní: 4 čekaly ve frontě", waitingNow == 4, "waiting=" + waitingNow);
        check("interaktivní: 9 naráz → 4 projdou po uvolnění, 5 dostane hned 503", ok200 == 4 && busy == 5 && other == 0,
                ok200 + "×206, " + busy + "×503, " + other + "× jiné");
        check("503 nese Retry-After: 1 a X-Busy", retryOk, "");
        check("interaktivní: souběh nikdy nepřekročil 1", li.peak() == 1, "peak=" + li.peak());

        // 2) hromadný pruh: celé soubory, 2 místa obsadí test, 2 čekají, 1 hned 503
        AgentHttpServer.Lane lb = s.laneBulk;
        lb.enter(deadline(10));
        lb.enter(deadline(10));
        final List<Resp>[] rb = new List[1];
        final String fu = fileUrl;
        t = new Thread(new Runnable() {
            public void run() {
                try { rb[0] = burst(fu, null, 3); } catch (Exception e) { }
            }
        });
        t.start();
        Thread.sleep(500);
        lb.leave();
        lb.leave();
        t.join();
        ok200 = 0; busy = 0; other = 0;
        for (Resp x : rb[0]) {
            if (x.code == 200 && java.util.Arrays.equals(x.body, data)) ok200++;
            else if (x.code == 503) busy++;
            else other++;
        }
        check("hromadný: 3 naráz při plném pruhu → 2 čekají a projdou celé, 1× 503", ok200 == 2 && busy == 1 && other == 0,
                ok200 + "×200, " + busy + "×503, " + other + "× jiné");
        check("hromadný: souběh nikdy nepřekročil 2", lb.peak() <= 2, "peak=" + lb.peak());

        // 3) MD5: 6 dotazů na stejný soubor → spočítá se jednou, ostatní se připojí
        String want = md5hex(data);
        long before = s.md5Computed();
        lb.enter(deadline(10));
        lb.enter(deadline(10));                   // první MD5 projde md5 pruhem a čeká na bulk
        final Resp[] first = new Resp[1];
        final String mu = base + "/md5?path=big.bin";
        Thread lead = new Thread(new Runnable() { public void run() { first[0] = get(mu, null); } });
        lead.start();
        Thread.sleep(300);
        final List<Resp>[] rm = new List[1];
        t = new Thread(new Runnable() {
            public void run() {
                try { rm[0] = burst(mu, null, 5); } catch (Exception e) { }
            }
        });
        t.start();
        Thread.sleep(400);
        lb.leave();
        lb.leave();
        lead.join();
        t.join();
        int same = first[0].code == 200 && new String(first[0].body, "UTF-8").trim().equals(want) ? 1 : 0;
        int joined = 0;
        for (Resp x : rm[0]) {
            if (x.code == 200 && new String(x.body, "UTF-8").trim().equals(want)) same++;
            if ("join".equals(x.cache)) joined++;
        }
        check("MD5: všech 6 odpovědí sedí s lokálním MD5", same == 6, same + "/6");
        check("MD5: spočítáno jen jednou, 5 se připojilo", s.md5Computed() - before == 1 && joined == 5,
                "spočítáno " + (s.md5Computed() - before) + "×, připojeno " + joined);
        r = get(mu, null);
        check("MD5: další dotaz jde z cache", r.code == 200 && new String(r.body, "UTF-8").trim().equals(want), "code " + r.code);

        // 4) všechna vlákna obsazená (16 spojení bez požadavku) → 17. dostane 503 z accept vlákna, ping pak zase jde
        List<Socket> idle = new ArrayList<Socket>();
        for (int i = 0; i < AgentHttpServer.MAX_THREADS; i++) {
            idle.add(new Socket("127.0.0.1", s.port()));
        }
        Thread.sleep(400);
        Resp full = get(base + "/ping", null);
        check("plný pool → 503 X-Busy: pool, ne přerušené spojení", full.code == 503 && "pool".equals(full.busy),
                full.code + " " + full.busy);
        for (Socket k : idle) k.close();
        Thread.sleep(400);
        Resp after = get(base + "/ping", null);
        check("po uvolnění vláken ping zase odpovídá", after.code == 200, "code " + after.code);

        // 6) klient zmizí uprostřed stahování (nečte): hlídač zápisu zavře spojení a uvolní pruh
        File huge = new File(tmp, "huge.bin");
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(huge, "rw");
        raf.setLength(48L * 1024 * 1024);   // řídký soubor, víc než pojmou buffery socketů na localhostu
        raf.close();
        long stalledBefore = s.stalled();
        long busyBefore = lb.served();
        Socket mute = new Socket("127.0.0.1", s.port());
        mute.setReceiveBufferSize(64 * 1024);
        OutputStream mo = mute.getOutputStream();
        mo.write("GET /file?path=huge.bin HTTP/1.1\r\nHost: x\r\n\r\n".getBytes("ISO-8859-1"));
        mo.flush();
        Thread.sleep(800);
        boolean heldWhileStuck = lb.active() == 1;
        long t0 = System.nanoTime();
        while (lb.active() > 0 && (System.nanoTime() - t0) < 8000000000L) Thread.sleep(100);
        long freedMs = (System.nanoTime() - t0) / 1000000L;
        check("hlídač: zaseknutý zápis drží pruh, dokud ho hlídač nezavře", heldWhileStuck && lb.served() == busyBefore + 1,
                "active=" + lb.active());
        check("hlídač: po ~stallMs bez postupu se spojení zavře a pruh uvolní", lb.active() == 0 && s.stalled() == stalledBefore + 1
                && freedMs < 6000, "active=" + lb.active() + " stalled+" + (s.stalled() - stalledBefore) + " za " + freedMs + " ms");
        mute.close();
        r = get(fileUrl, null);
        check("hlídač: další stažení pak projde", r.code == 200 && java.util.Arrays.equals(r.body, data), "code " + r.code);

        // 5) sonda kamery: souběžný /probe se odmítne hned
        s.laneProbe.enter(deadline(10));
        Resp pr = get(base + "/probe?k=test", null);
        s.laneProbe.leave();
        check("/probe při běžící sondě → hned 503", pr.code == 503 && pr.ms < 1000 && "probe".equals(pr.busy), pr.code + " za " + pr.ms + " ms");
        pr = get(base + "/probe?k=test", null);
        check("/probe jinak projde", pr.code == 200, "code " + pr.code);
    }

    static final class Hk implements AgentHttpServer.Hooks {
        public void fillStatus(Json j) { }
        public String probe(boolean lens) { return "probe ok\n"; }
        public String wakelock(String mode) { return "ok"; }
        public void stop() { }
        public String caps() { return ""; }
        public String setTime(long ms) { return "OK"; }
        public String setAutoPowerOff(int value) { return "OK"; }
    }
}
