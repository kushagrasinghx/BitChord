package com.music.bitchord.playback.dlna;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** One local endpoint per DLNA session. No remote URL, credentials or file paths in requests. */
final class SonosRelay implements Closeable {
    private static final class Entry {
        final File file;
        final long size;
        final boolean flac;
        Entry(File f,long n) { file=f; size=n; flac=f.getName().endsWith(".flac"); }
        void delete() { file.delete(); }
    }
    private final Map<String,Entry> tracks = new LinkedHashMap<>();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(0, 5, 15, TimeUnit.SECONDS, new SynchronousQueue<>());
    private ServerSocket listener;
    private InetAddress peer;
    private final Set<String> allowed = new HashSet<>();
    SonosRelay(List<String> hosts) {
        for(String host:hosts) if(host.matches("([0-9]{1,3}[.]){3}[0-9]{1,3}")) allowed.add(host);
    }
    boolean accepts(InetAddress source) {
        return peer.equals(source) || (source.isSiteLocalAddress() && allowed.contains(source.getHostAddress()));
    }
    private boolean closed;

    synchronized String publish(String transport, File file, long size) throws IOException {
        if (closed) throw new IOException("session ended");
        InetAddress remote = InetAddress.getByName(new URL(transport).getHost());
        if (!remote.isSiteLocalAddress() || !(remote instanceof Inet4Address)) throw new IOException("Expected LAN IPv4");
        if (listener == null) {
            peer = remote;
            try (DatagramSocket route = new DatagramSocket()) {
                route.connect(remote, 1400);
                listener = new ServerSocket(0, 8, route.getLocalAddress());
            }
            Thread acceptor = new Thread(this::accept, "SonosRelay");
            acceptor.setDaemon(true);
            acceptor.start();
        }
        if (!remote.equals(peer)) throw new IOException("speaker changed");
        String key = "/" + UUID.randomUUID() + (file.getName().endsWith(".flac") ? ".flac" : ".m4a");
        tracks.put(key,new Entry(file,size));
        while (tracks.size()>3) tracks.remove(tracks.keySet().iterator().next()).delete();
        return "http://" + listener.getInetAddress().getHostAddress() + ":" + listener.getLocalPort() + key;
    }
    private void accept() {
        while (!listener.isClosed()) {
            try {
                Socket s = listener.accept();
                if (!accepts(s.getInetAddress())) { s.close(); continue; }
                try { pool.execute(() -> serve(s)); }
                catch (RejectedExecutionException full) { s.close(); }
            } catch (IOException stop) { return; }
        }
    }
    private static void send(OutputStream out, String headers) throws IOException {
        out.write(("HTTP/1.1 " + headers + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }
    private void serve(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(7000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            StringBuilder buf = new StringBuilder();
            while (buf.length()<16384) {
                int c = in.read();
                if (c<0) return;
                buf.append((char)c);
                if (c==10 && buf.length()>=4 && buf.substring(buf.length()-4).equals("\r\n\r\n")) break;
            }
            String[] req = buf.toString().split("\r\n");
            String[] line = req[0].split(" ");
            if (line.length!=3 || !line[0].matches("GET|HEAD")) return;
            OutputStream out = s.getOutputStream();
            Entry file;
            synchronized(this) { file=tracks.get(line[1]); }
            if (file==null) { send(out,"404 Not Found\r\nContent-Length: 0"); return; }
            try (RandomAccessFile source = new RandomAccessFile(file.file,"r")) {
                long n=file.size, start=0, end=n-1;
                boolean partial=false;
                for (String h:req) {
                    if (!h.regionMatches(true,0,"Range:",0,6)) continue;
                    Matcher m=Pattern.compile("(?i)bytes=(\\d*)-(\\d*)").matcher(h.substring(6).trim());
                    if (!m.matches()) continue;
                    partial=true;
                    if (m.group(1).isEmpty()) start=Math.max(0,n-Long.parseLong(m.group(2)));
                    else {
                        start=Long.parseLong(m.group(1));
                        if (!m.group(2).isEmpty()) end=Math.min(end,Long.parseLong(m.group(2)));
                    }
                }
                if (start>end) { send(out,"416 Range Not Satisfiable\r\nContent-Range: bytes */"+n+"\r\nContent-Length: 0"); return; }
                long left=end-start+1;
                android.util.Log.i("BitChordDlna", "Relay " + line[0] + " status=" + (partial ? 206 : 200)
                        + " format=" + (file.flac ? "flac" : "m4a") + " bytes=" + left);
                send(out,(partial ? "206 Partial Content\r\nContent-Range: bytes "+start+"-"+end+"/"+n : "200 OK")
                    +"\r\nContent-Type: "+(file.flac?"audio/flac":"audio/mp4")+"\r\nAccept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\nContent-Length: "+left);
                if (line[0].equals("HEAD")) return;
                source.seek(start);
                byte[] chunk = new byte[32768];
                while (left>0 && !Thread.currentThread().isInterrupted()) {
                    // A player may seek beyond the prefix already written. Wait for that range.
                    long until = System.nanoTime()+TimeUnit.SECONDS.toNanos(25);
                    while (source.length()<=source.getFilePointer()) {
                        if (System.nanoTime()>until || !file.file.exists()) return;
                        try { Thread.sleep(30); } catch (InterruptedException e) { return; }
                    }
                    int got=source.read(chunk,0,(int)Math.min(left,chunk.length));
                    if (got<=0) break;
                    out.write(chunk,0,got);
                    left-=got;
                }
            }
        } catch (IOException | RuntimeException ignored) { /* receivers close ranges early on seek */ }
    }
    @Override public synchronized void close() {
        closed=true;
        if (listener!=null) try { listener.close(); } catch(IOException ignored) {}
        pool.shutdownNow();
        for (Entry f:tracks.values()) f.delete();
        tracks.clear();
    }
}
