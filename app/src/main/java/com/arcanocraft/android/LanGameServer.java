package com.arcanocraft.android;

import android.content.res.AssetManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class LanGameServer implements AutoCloseable {
    static final int PORT = 8765;
    private static final int MAX_FRAME_SIZE = 1_048_576;
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private final AssetManager assets;
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Set<Peer> peers = Collections.newSetFromMap(new ConcurrentHashMap<Peer, Boolean>());
    private volatile ServerSocket serverSocket;
    private volatile String roomSeed = "";
    private volatile JSONObject roomMods;

    LanGameServer(AssetManager assets) {
        this.assets = assets;
    }

    void start() throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress("0.0.0.0", PORT), 24);
        serverSocket = socket;
        Thread acceptThread = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket client = socket.accept();
                    client.setTcpNoDelay(true);
                    workers.execute(() -> handle(client));
                } catch (IOException error) {
                    if (!socket.isClosed()) {
                        android.util.Log.w("ArcanoLAN", "Connection accept failed", error);
                    }
                }
            }
        }, "arcano-lan-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void handle(Socket socket) {
        Peer peer = null;
        try (Socket client = socket;
             BufferedInputStream input = new BufferedInputStream(client.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(client.getOutputStream())) {
            String request = readLine(input);
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length < 2) return;
            String path = parts[1].split("\\?", 2)[0];
            String websocketKey = null;
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && "sec-websocket-key".equalsIgnoreCase(line.substring(0, colon).trim())) {
                    websocketKey = line.substring(colon + 1).trim();
                }
            }

            if ("/ws".equals(path) && websocketKey != null) {
                String accept = websocketAccept(websocketKey);
                output.write(("HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                output.flush();
                peer = new Peer(UUID.randomUUID().toString(), client, input, output);
                peers.add(peer);
                sendWelcome(peer);
                readFrames(peer);
                return;
            }

            if (!"GET".equalsIgnoreCase(parts[0]) && !"HEAD".equalsIgnoreCase(parts[0])) {
                writeResponse(output, 405, "Method Not Allowed", "text/plain", new byte[0], "HEAD".equalsIgnoreCase(parts[0]));
                return;
            }
            String asset = "/".equals(path) || "/index.html".equals(path)
                    ? "game.html"
                    : "/three.min.js".equals(path) ? "three.min.js" : null;
            if (asset == null) {
                writeResponse(output, 404, "Not Found", "text/plain", "Not found".getBytes(StandardCharsets.UTF_8), "HEAD".equalsIgnoreCase(parts[0]));
                return;
            }
            byte[] body = readAsset(asset);
            String type = asset.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/html; charset=utf-8";
            writeResponse(output, 200, "OK", type, body, "HEAD".equalsIgnoreCase(parts[0]));
        } catch (IOException | JSONException error) {
            android.util.Log.d("ArcanoLAN", "Client disconnected", error);
        } finally {
            if (peer != null) {
                peers.remove(peer);
                try {
                    broadcast(new JSONObject().put("type", "leave").put("id", peer.id), peer);
                } catch (JSONException ignored) {
                    // The disconnect notification is best-effort.
                }
            }
        }
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream input = assets.open(name); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16_384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private void writeResponse(BufferedOutputStream output, int code, String reason, String type, byte[] body, boolean head) throws IOException {
        output.write(("HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        if (!head) output.write(body);
        output.flush();
    }

    private void sendWelcome(Peer peer) throws IOException, JSONException {
        JSONArray players = new JSONArray();
        for (Peer existing : peers) {
            if (existing != peer && existing.lastState != null) players.put(new JSONObject(existing.lastState.toString()));
        }
        JSONObject welcome = new JSONObject()
                .put("type", "welcome")
                .put("id", peer.id)
                .put("roomSeed", roomSeed)
                .put("players", players);
        if (roomMods != null) welcome.put("mods", new JSONObject(roomMods.toString()));
        peer.send(welcome.toString());
    }

    private void readFrames(Peer peer) throws IOException, JSONException {
        ByteArrayOutputStream fragmented = null;
        while (!peer.socketInputClosed()) {
            int first = peer.input.read();
            if (first < 0) return;
            int second = peer.input.read();
            if (second < 0) return;
            boolean finalFrame = (first & 0x80) != 0;
            int opcode = first & 0x0f;
            boolean masked = (second & 0x80) != 0;
            long length = second & 0x7f;
            if (length == 126) {
                length = ((long) readByte(peer.input) << 8) | readByte(peer.input);
            } else if (length == 127) {
                length = 0;
                for (int i = 0; i < 8; i++) length = (length << 8) | readByte(peer.input);
            }
            if (length < 0 || length > MAX_FRAME_SIZE || (fragmented != null && fragmented.size() + length > MAX_FRAME_SIZE)) return;
            byte[] mask = masked ? readBytes(peer.input, 4) : null;
            byte[] payload = readBytes(peer.input, (int) length);
            if (masked) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            if (opcode == 8) return;
            if (opcode == 9) {
                peer.sendFrame(10, payload);
                continue;
            }
            if (opcode == 1) {
                if (fragmented != null) return;
                fragmented = new ByteArrayOutputStream(payload.length);
                fragmented.write(payload);
                if (finalFrame) {
                    handleMessage(peer, new String(fragmented.toByteArray(), StandardCharsets.UTF_8));
                    fragmented = null;
                }
            } else if (opcode == 0 && fragmented != null) {
                fragmented.write(payload);
                if (finalFrame) {
                    handleMessage(peer, new String(fragmented.toByteArray(), StandardCharsets.UTF_8));
                    fragmented = null;
                }
            }
        }
    }

    private void handleMessage(Peer peer, String text) throws IOException, JSONException {
        JSONObject incoming = new JSONObject(text);
        String type = incoming.optString("type", "");
        if ("room".equals(type)) {
            roomSeed = incoming.optString("seed", "");
            roomMods = incoming.optJSONObject("mods");
            return;
        }
        if ("state".equals(type)) {
            JSONObject state = new JSONObject()
                    .put("type", "state")
                    .put("id", peer.id)
                    .put("name", cleanName(incoming.optString("name", "Aventurero")))
                    .put("x", finite(incoming.optDouble("x")))
                    .put("y", finite(incoming.optDouble("y")))
                    .put("z", finite(incoming.optDouble("z")))
                    .put("yaw", finite(incoming.optDouble("yaw")))
                    .put("moving", incoming.optBoolean("moving"))
                    .put("held", Math.max(0, Math.min(255, incoming.optInt("held"))))
                    .put("armor", incoming.optInt("armor", 0));
            peer.lastState = state;
            broadcast(state, peer);
            return;
        }
        if ("block".equals(type)) {
            JSONObject block = new JSONObject()
                    .put("type", "block")
                    .put("x", clampInt(incoming.optInt("x"), -32768, 32767))
                    .put("y", clampInt(incoming.optInt("y"), 0, 255))
                    .put("z", clampInt(incoming.optInt("z"), -32768, 32767))
                    .put("v", clampInt(incoming.optInt("v"), 0, 255));
            broadcast(block, peer);
        }
    }

    private static String cleanName(String value) {
        String name = value.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) name = "Aventurero";
        return name.length() > 16 ? name.substring(0, 16) : name;
    }

    private static double finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value) ? Math.max(-1_000_000, Math.min(1_000_000, value)) : 0;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void broadcast(JSONObject message, Peer except) {
        String text = message.toString();
        for (Peer peer : peers) {
            if (peer == except) continue;
            try {
                peer.send(text);
            } catch (IOException error) {
                try { peer.socket.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static String readLine(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') break;
            if (value != '\r') line.write(value);
            if (line.size() > 16_384) throw new IOException("HTTP header too large");
        }
        if (value == -1 && line.size() == 0) return null;
        return line.toString("US-ASCII");
    }

    private static int readByte(InputStream input) throws IOException {
        int value = input.read();
        if (value < 0) throw new IOException("Unexpected end of WebSocket frame");
        return value;
    }

    private static byte[] readBytes(InputStream input, int length) throws IOException {
        byte[] bytes = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = input.read(bytes, offset, length - offset);
            if (count < 0) throw new IOException("Unexpected end of WebSocket frame");
            offset += count;
        }
        return bytes;
    }

    private static String websocketAccept(String key) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest((key + WEBSOCKET_GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.encodeToString(digest, Base64.NO_WRAP);
        } catch (Exception error) {
            throw new IOException("Could not complete WebSocket handshake", error);
        }
    }

    @Override
    public void close() {
        ServerSocket socket = serverSocket;
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        for (Peer peer : peers) {
            try { peer.socket.close(); } catch (IOException ignored) { }
        }
        peers.clear();
        workers.shutdownNow();
    }

    private static final class Peer {
        final String id;
        final Socket socket;
        final BufferedInputStream input;
        final BufferedOutputStream output;
        volatile JSONObject lastState;

        Peer(String id, Socket socket, BufferedInputStream input, BufferedOutputStream output) {
            this.id = id;
            this.socket = socket;
            this.input = input;
            this.output = output;
        }

        boolean socketInputClosed() {
            return socket.isClosed();
        }

        synchronized void send(String text) throws IOException {
            sendFrame(1, text.getBytes(StandardCharsets.UTF_8));
        }

        synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
            output.write(0x80 | opcode);
            if (payload.length < 126) {
                output.write(payload.length);
            } else if (payload.length <= 65_535) {
                output.write(126);
                output.write((payload.length >>> 8) & 0xff);
                output.write(payload.length & 0xff);
            } else {
                output.write(127);
                long length = payload.length;
                for (int i = 7; i >= 0; i--) output.write((int) ((length >>> (8 * i)) & 0xff));
            }
            output.write(payload);
            output.flush();
        }
    }
}
