package in.weenja.bttvremote.tv;

import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import in.weenja.bttvremote.common.Protocol;

/**
 * Desktop tests for the LG TV Wi-Fi link. Plain main(), no JUnit, no Android.
 * The message formats are checked against the iPhone app's tests (ios/TVRemoteTests/BoxProtocolTests.swift,
 * webosPieces) and its TVLink.swift. With a mock directory argument, the link also runs against
 * ios/scripts/mock-box.py in webos mode (remote/test/lg.sh starts it). Nothing goes to a real TV.
 */
public final class LgLinkTest {

    private static int failures;
    private static int count;

    public static void main(String[] args) throws Exception {
        String repo = System.getProperty("repo", "..");
        messageFormats(repo);
        jsonParsing();
        webSocketFrames();
        wakeOnLan();
        store();
        finderParsing();
        finderAgainstLocalResponder();
        notStarted();
        if (args.length > 0) {
            int before = count;
            againstMockTv(args[0]);
            System.out.println("integration against the webOS mock: " + (count - before) + " checks");
        }
        else System.out.println("(integration against the webOS mock skipped: no mock directory given)");
        System.out.println(failures == 0 ? "LG link: all " + count + " checks passed" : "LG link: " + failures + " of " + count + " checks FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void check(String what, boolean ok) {
        count++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + what);
        }
    }

    private static void eq(String what, Object expected, Object actual) {
        count++;
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + what + "\n  expected: " + expected + "\n  actual:   " + actual);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }

    // ---- message formats (the Swift test webosPieces, and TVLink.swift) ----

    @SuppressWarnings("unchecked")
    private static void messageFormats(String repo) throws IOException {
        // TVLink.magicPacket("AA:bb:CC:dd:EE:ff")
        byte[] p = Wol.magicPacket("AA:bb:CC:dd:EE:ff");
        check("magic packet", p != null);
        eq("magic packet length", 102, p.length);
        eq("magic packet start", "ffffffffffff", hex(Arrays.copyOfRange(p, 0, 6)));
        eq("magic packet first MAC", "aabbccddeeff", hex(Arrays.copyOfRange(p, 6, 12)));
        eq("magic packet last MAC", "aabbccddeeff", hex(Arrays.copyOfRange(p, 96, 102)));
        StringBuilder full = new StringBuilder("ffffffffffff");
        for (int i = 0; i < 16; i++) full.append("aabbccddeeff");
        eq("magic packet bytes", full.toString(), hex(p));
        eq("magic packet: short MAC", null, Wol.magicPacket("aa:bb:cc"));
        eq("magic packet: not hex", null, Wol.magicPacket("zz:bb:cc:dd:ee:ff"));
        eq("magic packet: dashes", hex(p), hex(Wol.magicPacket("aa-bb-cc-dd-ee-ff")));

        // TVLink.buttonMessage("UP")
        eq("button message", "type:button\nname:UP\n\n", LgLink.buttonMessage("UP"));

        // TVLink.registration(clientKey: nil / "abc")
        Map<String, Object> first = LgLink.registration(null);
        Map<String, Object> payload = (Map<String, Object>) first.get("payload");
        eq("register type", "register", first.get("type"));
        eq("register id", "register_0", first.get("id"));
        eq("pairing type", "PROMPT", payload.get("pairingType"));
        check("no client key the first time", !payload.containsKey("client-key"));
        List<String> permissions = (List<String>) ((Map<String, Object>) payload.get("manifest")).get("permissions");
        check("CONTROL_POWER and CONTROL_INPUT_TEXT", permissions.contains("CONTROL_POWER") && permissions.contains("CONTROL_INPUT_TEXT"));
        Map<String, Object> later = (Map<String, Object>) LgLink.registration("abc").get("payload");
        eq("client key later", "abc", later.get("client-key"));

        // TVLink.json(["b": 1, "a": "x"]) == {"a":"x","b":1}
        Map<String, Object> ba = new HashMap<>();
        ba.put("b", 1);
        ba.put("a", "x");
        eq("sorted JSON", "{\"a\":\"x\",\"b\":1}", Json.write(ba));

        // The whole registration, byte for byte what JSONSerialization (.sortedKeys) makes of the Swift dictionary
        StringBuilder perms = new StringBuilder();
        for (String s : LgLink.PERMISSIONS) perms.append(perms.length() == 0 ? "" : ",").append('"').append(s).append('"');
        eq("registration JSON",
                "{\"id\":\"register_0\",\"payload\":{\"client-key\":\"k1\",\"forcePairing\":false,\"manifest\":"
                        + "{\"appVersion\":\"1.1\",\"manifestVersion\":1,\"permissions\":[" + perms + "]},"
                        + "\"pairingType\":\"PROMPT\"},\"type\":\"register\"}",
                Json.write(LgLink.registration("k1")));

        // The same permissions as the iPhone app, in the same order
        File swift = new File(repo, "ios/TVRemote/Box/TVLink.swift");
        if (swift.exists()) {
            String text = new String(Files.readAllBytes(swift.toPath()), StandardCharsets.UTF_8);
            Matcher block = Pattern.compile("\"permissions\": \\[(.*?)\\]", Pattern.DOTALL).matcher(text);
            check("permissions block in TVLink.swift", block.find());
            List<String> fromSwift = new ArrayList<>();
            Matcher item = Pattern.compile("\"([A-Z_]+)\"").matcher(block.group(1));
            while (item.find()) fromSwift.add(item.group(1));
            eq("permissions = TVLink.swift", fromSwift, Arrays.asList(LgLink.PERMISSIONS));
            // The same request URIs as the iPhone app
            for (String uri : new String[]{"system/turnOff", "system/turnOn", "com.webos.service.ime/insertText",
                    "com.webos.service.ime/deleteCharacters", "com.webos.service.ime/sendEnterKey",
                    LgLink.POINTER_SOCKET, LgLink.POWER_STATE, "com.webos.service.connectionmanager/getinfo",
                    "com.webos.media/getForegroundAppInfo", "com.webos.service.ime/registerRemoteKeyboard",
                    "system/getSystemInfo"}) {
                check("TVLink.swift uses " + uri, text.contains("\"" + uri + "\""));
            }
        } else {
            System.out.println("(TVLink.swift not found: permissions not compared)");
        }

        // A request. The Swift app writes the same, with "\/" for each slash (JSONSerialization's escape)
        eq("request JSON", "{\"id\":\"7\",\"payload\":{\"count\":2},\"type\":\"request\",\"uri\":\"ssap://com.webos.service.ime/deleteCharacters\"}",
                Json.write(LgLink.requestMessage("7", false, "com.webos.service.ime/deleteCharacters", Collections.singletonMap("count", 2))));
        eq("subscribe JSON", "{\"id\":\"8\",\"payload\":{},\"type\":\"subscribe\",\"uri\":\"ssap://" + LgLink.POWER_STATE + "\"}",
                Json.write(LgLink.requestMessage("8", true, LgLink.POWER_STATE, Collections.emptyMap())));
        Map<String, Object> text = new HashMap<>();
        text.put("text", "a\"b\\c\n é");
        text.put("replace", 0);
        eq("text payload escapes", "{\"replace\":0,\"text\":\"a\\\"b\\\\c\\n é\"}", Json.write(text));

        // Buttons: the same names as TVLink.button(_:)
        int[] actions = {Protocol.UP, Protocol.DOWN, Protocol.LEFT, Protocol.RIGHT, Protocol.OK, Protocol.BACK, Protocol.HOME,
                Protocol.SETTINGS, Protocol.INPUT, Protocol.VOLUME_UP, Protocol.VOLUME_DOWN, Protocol.MUTE, Protocol.REWIND,
                Protocol.FAST_FORWARD};
        String[] names = {"UP", "DOWN", "LEFT", "RIGHT", "ENTER", "BACK", "HOME", "MENU", "INPUT_HUB", "VOLUMEUP",
                "VOLUMEDOWN", "MUTE", "REWIND", "FASTFORWARD"};
        for (int i = 0; i < actions.length; i++) eq("button " + Protocol.name(actions[i]), names[i], LgLink.buttonName(actions[i]));
        eq("power is not a button", null, LgLink.buttonName(Protocol.POWER));

        // Pointer socket: the TV names it with ws:// and 3000 even when it takes only wss:// on 3001
        eq("pointer URL, TLS", "wss://192.168.1.20:3001/resources/abc/netinput.pointer.sock",
                LgLink.pointerUrl("ws://192.168.1.20:3000/resources/abc/netinput.pointer.sock", true));
        eq("pointer URL, plain", "ws://192.168.1.20:3000/resources/abc/netinput.pointer.sock",
                LgLink.pointerUrl("ws://192.168.1.20:3000/resources/abc/netinput.pointer.sock", false));
        eq("pointer URL, already wss", "wss://192.168.1.20:3001/x", LgLink.pointerUrl("wss://192.168.1.20:3001/x", true));
        eq("pointer URL, the link's host", "wss://10.0.2.2:3001/resources/abc/netinput.pointer.sock",
                LgLink.pointerUrl("ws://127.0.0.1:3000/resources/abc/netinput.pointer.sock", true, "10.0.2.2"));
        eq("pointer URL, IPv6 host", "ws://[fe80::1]:3000/p",
                LgLink.pointerUrl("ws://192.168.1.20:3000/p", false, "fe80::1"));

        // MAC addresses from connectionmanager/getinfo (as the mock answers): zeros left out
        Map<String, Object> info = Json.obj(Json.parse("{\"returnValue\":true,\"wiredInfo\":{\"macAddress\":\"aa:bb:cc:dd:ee:ff\"},"
                + "\"wifiInfo\":{\"macAddress\":\"00:00:00:00:00:00\"}}"));
        eq("MACs", Collections.singletonList("aa:bb:cc:dd:ee:ff"), LgLink.macs(info));
        eq("MACs, nothing", new ArrayList<>(), LgLink.macs(null));

        // Status reasons
        eq("reason timeout", "the TV does not answer (off?)", LgLink.reason(new SocketTimeoutException("Connect timed out")));
        eq("reason refused", "the TV refused the link (off?)", LgLink.reason(new java.net.ConnectException("Connection refused")));
        eq("reason no Wi-Fi", "no Wi-Fi", LgLink.reason(new java.net.ConnectException("connect failed: ENETUNREACH (Network is unreachable)")));
        eq("reason closed", "the TV closed the link", LgLink.reason(new java.io.EOFException("x")));
    }

    private static void jsonParsing() {
        Map<String, Object> m = Json.obj(Json.parse(" {\"type\":\"response\",\"id\":\"3\",\"payload\":{\"returnValue\":true,"
                + "\"n\":-12,\"f\":1.5e2,\"s\":\"a\\u00e9\\\"\\/\\n\",\"list\":[1,\"x\",null,false],\"o\":{}}} "));
        check("JSON object", m != null);
        Map<String, Object> payload = Json.obj(m.get("payload"));
        eq("JSON string", "response", m.get("type"));
        eq("JSON true", Boolean.TRUE, payload.get("returnValue"));
        eq("JSON integer", -12L, payload.get("n"));
        eq("JSON double", 150.0, payload.get("f"));
        eq("JSON escapes", "aé\"/\n", payload.get("s"));
        eq("JSON list", Arrays.asList(1L, "x", null, false), payload.get("list"));
        eq("JSON empty object", new HashMap<>(), payload.get("o"));
        eq("JSON id as text", "3", Json.str(m.get("id")));
        eq("JSON number id as text", "3", Json.str(Json.parse("3")));
        boolean threw = false;
        try {
            Json.parse("{\"a\":}");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("bad JSON throws", threw);
        threw = false;
        try {
            Json.parse("{\"a\":1} x");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("text after JSON throws", threw);
        eq("JSON round trip", "{\"a\":[1,2.5,\"x\",true,null],\"b\":{\"c\":\"d\"}}",
                Json.write(Json.parse("{\"b\":{\"c\":\"d\"},\"a\":[1,2.5,\"x\",true,null]}")));
    }

    private static void webSocketFrames() throws IOException {
        // RFC 6455, 1.3: the accept hash of the sample nonce
        eq("accept hash", "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.accept("dGhlIHNhbXBsZSBub25jZQ=="));
        // RFC 6455, 5.7: a masked "Hello"
        eq("masked Hello frame", "818537fa213d7f9f4d5158",
                hex(WebSocket.frame(1, "Hello".getBytes(StandardCharsets.US_ASCII), new byte[]{0x37, (byte) 0xfa, 0x21, 0x3d})));
        byte[] f200 = WebSocket.frame(1, new byte[200], new byte[4]);
        eq("200-byte frame header", "81fe00c8", hex(Arrays.copyOfRange(f200, 0, 4)));
        eq("200-byte frame length", 2 + 2 + 4 + 200, f200.length);
        byte[] f70k = WebSocket.frame(1, new byte[70_000], new byte[4]);
        eq("70000-byte frame header", "81ff0000000000011170", hex(Arrays.copyOfRange(f70k, 0, 10)));
        // Upgrade answers
        String key = "dGhlIHNhbXBsZSBub25jZQ==";
        boolean ok = true;
        try {
            WebSocket.checkUpgrade("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n", key);
        } catch (IOException e) {
            ok = false;
        }
        check("101 with the right hash", ok);
        boolean refused = false;
        try {
            WebSocket.checkUpgrade("HTTP/1.1 200 OK\r\ncontent-type: text/html\r\n\r\n", key);
        } catch (IOException e) {
            refused = true;
        }
        check("200 is no WebSocket", refused);
        boolean badHash = false;
        try {
            WebSocket.checkUpgrade("HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: nope\r\n\r\n", key);
        } catch (IOException e) {
            badHash = true;
        }
        check("wrong accept hash refused", badHash);
        eq("URL parts", "true 192.168.1.20 3001 /resources/x", url("wss://192.168.1.20:3001/resources/x"));
        eq("URL default path", "false 10.0.0.2 3000 /", url("ws://10.0.0.2:3000"));
    }

    private static String url(String u) throws IOException {
        WebSocket.Url p = WebSocket.Url.parse(u);
        return p.secure + " " + p.host + " " + p.port + " " + p.path;
    }

    private static void wakeOnLan() throws IOException {
        eq("WoL targets", Arrays.asList("192.168.1.20", "192.168.1.255", "255.255.255.255"), Wol.targets("192.168.1.20"));
        eq("WoL targets, no address", new ArrayList<>(), Wol.targets(""));
        // A packet to a local port
        try (DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            s.setSoTimeout(2000);
            check("WoL sent", Wol.send("127.0.0.1", Arrays.asList("aa:bb:cc:dd:ee:ff", "bad"), s.getLocalPort()));
            DatagramPacket got = new DatagramPacket(new byte[256], 256);
            s.receive(got);
            eq("WoL packet received", hex(Wol.magicPacket("aa:bb:cc:dd:ee:ff")), hex(Arrays.copyOf(got.getData(), got.getLength())));
        }
        check("WoL without a MAC sends nothing", !Wol.send("127.0.0.1", new ArrayList<>(), 9));
    }

    private static void store() throws IOException {
        File dir = Files.createTempDirectory("lgstore").toFile();
        LgStore s = new LgStore(new File(dir, "lg"));
        check("not paired at first", !LgLink.paired(new File(dir, "lg")));
        s.put(LgStore.KEY, "key1");
        s.macs(Arrays.asList("aa:bb:cc:dd:ee:ff", "11:22:33:44:55:66"));
        s.put(LgStore.SECURE, "true");
        s.put(LgStore.NAME, "LG OLED65G5PUA");
        check("paired", LgLink.paired(new File(dir, "lg")));
        eq("saved name", "LG OLED65G5PUA", LgLink.savedName(new File(dir, "lg")));
        eq("saved MACs", Arrays.asList("aa:bb:cc:dd:ee:ff", "11:22:33:44:55:66"), LgLink.savedMacs(new File(dir, "lg")));
        check("secure", new LgStore(new File(dir, "lg")).secure());
        LgLink.forget(new File(dir, "lg"));
        check("forgotten", !LgLink.paired(new File(dir, "lg")) && LgLink.savedMacs(new File(dir, "lg")).isEmpty()
                && LgLink.savedName(new File(dir, "lg")).isEmpty());
    }

    // ---- finding TVs ----

    private static final String DESCRIPTION = "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
            + "<deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType><friendlyName>Living room &amp; more</friendlyName>"
            + "<manufacturer>LG Electronics</manufacturer><modelName>OLED65G5PUA</modelName></device></root>";

    private static void finderParsing() {
        String search = LgFinder.searchMessage();
        check("M-SEARCH line", search.startsWith("M-SEARCH * HTTP/1.1\r\n"));
        check("M-SEARCH target", search.contains("\r\nST: urn:lge-com:service:webos-second-screen:1\r\n"));
        check("M-SEARCH host", search.contains("\r\nHOST: 239.255.255.250:1900\r\n") && search.endsWith("\r\n\r\n"));
        Map<String, String> h = LgFinder.parseResponse("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\n"
                + "LOCATION: http://192.168.1.20:1663/\r\nSERVER: WebOS/4.1.0 UPnP/1.0\r\n"
                + "ST: urn:lge-com:service:webos-second-screen:1\r\nUSN: uuid:abc::urn:lge-com:service:webos-second-screen:1\r\n\r\n");
        check("SSDP answer", h != null);
        eq("SSDP location", "http://192.168.1.20:1663/", h.get("location"));
        check("SSDP answer is an LG TV", LgFinder.isLgTv(h));
        Map<String, String> other = LgFinder.parseResponse("HTTP/1.1 200 OK\r\nST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n");
        check("another service is no LG TV", !LgFinder.isLgTv(other));
        eq("NOTIFY is no answer", null, LgFinder.parseResponse("NOTIFY * HTTP/1.1\r\nNT: x\r\n\r\n"));
        eq("friendly name", "Living room & more", LgFinder.xmlValue(DESCRIPTION, "friendlyName"));
        eq("model name", "OLED65G5PUA", LgFinder.xmlValue(DESCRIPTION, "modelName"));
        eq("missing tag", "", LgFinder.xmlValue(DESCRIPTION, "serialNumber"));
    }

    /** A fake TV on this computer: answers the M-SEARCH (sent to a local port, not the multicast group) and serves its description. */
    private static void finderAgainstLocalResponder() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/desc.xml", ex -> {
            byte[] body = DESCRIPTION.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream o = ex.getResponseBody()) {
                o.write(body);
            }
        });
        http.start();
        DatagramSocket responder = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        List<String> searches = new CopyOnWriteArrayList<>();
        Thread t = new Thread(() -> {
            byte[] buf = new byte[2048];
            while (!responder.isClosed()) {
                try {
                    DatagramPacket in = new DatagramPacket(buf, buf.length);
                    responder.receive(in);
                    String text = new String(in.getData(), 0, in.getLength(), StandardCharsets.US_ASCII);
                    searches.add(text);
                    if (!text.contains("webos-second-screen")) continue;
                    String answer = "HTTP/1.1 200 OK\r\nLOCATION: http://127.0.0.1:" + http.getAddress().getPort() + "/desc.xml\r\n"
                            + "ST: " + LgFinder.SERVICE + "\r\nUSN: uuid:test::" + LgFinder.SERVICE + "\r\n\r\n";
                    byte[] a = answer.getBytes(StandardCharsets.US_ASCII);
                    responder.send(new DatagramPacket(a, a.length, in.getSocketAddress()));
                    // and an answer for another service, which the finder skips
                    byte[] dial = "HTTP/1.1 200 OK\r\nST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
                    responder.send(new DatagramPacket(dial, dial.length, in.getSocketAddress()));
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        List<LgFinder.Found> found = new CopyOnWriteArrayList<>();
        List<List<LgFinder.Found>> done = new CopyOnWriteArrayList<>();
        new LgFinder("127.0.0.1", responder.getLocalPort()).scan(new LgFinder.Listener() {
            @Override
            public void found(LgFinder.Found f) {
                found.add(f);
            }

            @Override
            public void done(List<LgFinder.Found> all) {
                done.add(all);
            }
        });
        waitFor("finder done", 8000, () -> !done.isEmpty());
        responder.close();
        http.stop(0);
        check("M-SEARCH sent more than once", searches.size() >= 2);
        eq("one TV found (answers deduplicated)", 1, found.size());
        if (!done.isEmpty()) eq("done lists the TV", 1, done.get(0).size());
        if (!found.isEmpty()) {
            eq("found host", "127.0.0.1", found.get(0).host);
            eq("found name", "Living room & more", found.get(0).name);
            eq("found model", "OLED65G5PUA", found.get(0).model);
            eq("found label", "Living room & more · 127.0.0.1", found.get(0).label());
        }
        eq("no description: a plain name", "LG TV", LgFinder.describe("10.255.255.1", null).name);
    }

    // ---- the link ----

    /** A link that was never started fails at once, and its callbacks still run on the callbacks executor. */
    private static void notStarted() throws Exception {
        File dir = Files.createTempDirectory("lgidle").toFile();
        ExecutorService ui = Executors.newSingleThreadExecutor(daemon("test-ui"));
        List<Boolean> results = new CopyOnWriteArrayList<>();
        List<String> threads = new CopyOnWriteArrayList<>();
        LgLink link = new LgLink(dir, ui, (s, d) -> { });
        link.send(Protocol.UP, ok -> {
            results.add(ok);
            threads.add(Thread.currentThread().getName());
        });
        link.text("x", results::add);
        waitFor("results", 2000, () -> results.size() == 2);
        eq("not started: keys fail", Arrays.asList(false, false), new ArrayList<>(results));
        eq("results on the callbacks thread", "test-ui", threads.isEmpty() ? null : threads.get(0));
        check("not started: no wake without a MAC or address", !link.wake());
        check("not connected", !link.isConnected() && link.state == LgLink.OFF);
        ui.shutdown();
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** The same steps as the Swift test tvAgainstMockTV, against ios/scripts/mock-box.py webos (TLS on 3001 only). */
    private static void againstMockTv(String mockDir) throws Exception {
        String host = "127.0.0.1";
        File log = new File(mockDir, "log.txt");
        File dir = Files.createTempDirectory("lglink").toFile();
        check("mock answers on its remote-app port", LgLink.at(host));

        ExecutorService ui = Executors.newSingleThreadExecutor(daemon("test-ui"));
        List<Integer> states = new CopyOnWriteArrayList<>();
        List<Boolean> keyboard = new CopyOnWriteArrayList<>();
        LgLink tv = new LgLink(dir, ui, new LgLink.Listener() {
            @Override
            public void status(int state, String detail) {
                states.add(state);
            }

            @Override
            public void keyboard(boolean open) {
                keyboard.add(open);
            }
        });
        tv.start(host);
        if (!waitFor("connected (is another WebSocket server on port 3000?)", 15000, () -> tv.state == LgLink.CONNECTED)) {
            System.out.println("  link state " + tv.state + " · " + tv.detail);
            return;
        }
        check("the prompt on the TV (PAIRING)", states.contains(LgLink.PAIRING));
        check("paired: client key saved", LgLink.paired(dir));
        eq("saved client key", "mock-client-key", new LgStore(dir).key());
        check("TLS remembered (the mock takes only wss on 3001)", new LgStore(dir).secure());
        waitFor("model", 3000, () -> "LG OLED65G5PUA".equals(tv.model));
        eq("model", "LG OLED65G5PUA", tv.model);
        eq("saved name", "LG OLED65G5PUA", LgLink.savedName(dir));
        check("pointer socket", tv.hasPointer());
        waitFor("MAC", 3000, () -> !LgLink.savedMacs(dir).isEmpty());
        eq("saved MAC (zeros left out)", Collections.singletonList("aa:bb:cc:dd:ee:ff"), LgLink.savedMacs(dir));
        waitForLog(log, "register: prompt on the TV");
        waitForLog(log, "prompt accepted");
        eq("power state", "Active", tv.power);
        check("not in standby", !tv.standby());

        List<Boolean> r = new CopyOnWriteArrayList<>();
        for (int key : new int[]{Protocol.UP, Protocol.OK, Protocol.BACK, Protocol.SETTINGS, Protocol.INPUT,
                Protocol.VOLUME_UP, Protocol.MUTE, Protocol.PLAY_PAUSE}) {
            tv.send(key, r::add);
        }
        waitFor("8 results", 5000, () -> r.size() == 8);
        check("8 keys went out", r.size() == 8 && !r.contains(false));
        for (String line : new String[]{"button UP", "button ENTER", "button BACK", "button MENU", "button INPUT_HUB",
                "button VOLUMEUP", "button MUTE", "button PAUSE"}) {
            waitForLog(log, line);   // PAUSE: the TV said that something plays
        }
        tv.send(Protocol.HOME, r::add);
        waitFor("keyboard from the TV", 5000, () -> keyboard.contains(true));
        check("keyboard opened on the TV", keyboard.contains(true));

        tv.text("hi", r::add);
        tv.delete(2, r::add);
        tv.enter(r::add);
        waitForLog(log, "insert hi");
        waitForLog(log, "delete 2");
        waitForLog(log, "enter");
        tv.pointerMove(10, -5);
        tv.pointerClick(r::add);
        tv.scroll(1, r::add);
        waitForLog(log, "move 10 -5");
        waitForLog(log, "click");
        waitForLog(log, "scroll 40");
        waitFor("all results", 5000, () -> r.size() == 14);
        check("text, delete, enter, click, scroll went out", r.size() == 14 && !r.contains(false));
        tv.send(Protocol.POWER, r::add);
        waitForLog(log, "turn off");

        tv.stop();
        eq("stopped", LgLink.OFF, tv.state);
        LgLink.wolPort = 19009;   // the mock listens here (port 9 needs root on the Mac)
        check("wake: packets sent", tv.wake());
        waitForLog(log, "wol aa:bb:cc:dd:ee:ff");

        // Next time the TV knows the key: no prompt. A key pressed while it connects waits and goes out.
        int prompts = countLog(log, "register: prompt on the TV");
        List<Integer> states2 = new CopyOnWriteArrayList<>();
        LgLink again = new LgLink(dir, ui, (s, d) -> states2.add(s));
        eq("name known before the link is up", "LG OLED65G5PUA", again.model);
        List<Boolean> early = new CopyOnWriteArrayList<>();
        again.start(host);
        again.send(Protocol.DOWN, early::add);
        waitFor("connected again", 15000, () -> again.state == LgLink.CONNECTED);
        waitForLog(log, "register with key");
        eq("no new prompt", prompts, countLog(log, "register: prompt on the TV"));
        check("no PAIRING state with the key", !states2.contains(LgLink.PAIRING));
        waitFor("queued key", 3000, () -> !early.isEmpty());
        eq("a key pressed while connecting went out", Collections.singletonList(true), new ArrayList<>(early));
        waitForLog(log, "button DOWN");
        again.stop();
        ui.shutdown();
    }

    private static boolean waitFor(String what, long ms, BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                check("timed out waiting for " + what, false);
                return false;
            }
            Thread.sleep(20);
        }
        check(what, true);
        return true;
    }

    private static void waitForLog(File log, String line) throws InterruptedException {
        waitFor("mock log: " + line, 5000, () -> countLog(log, line) > 0);
    }

    private static int countLog(File log, String line) {
        try {
            int n = 0;
            for (String l : Files.readAllLines(log.toPath(), StandardCharsets.UTF_8)) if (l.equals(line)) n++;
            return n;
        } catch (IOException e) {
            return 0;
        }
    }

}
