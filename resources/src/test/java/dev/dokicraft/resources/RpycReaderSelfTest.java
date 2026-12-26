package dev.dokicraft.resources;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.DeflaterOutputStream;

/** Synthetic-only tests. No original DDLC assets or compiled scripts are required. */
public final class RpycReaderSelfTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        byte[] pickle = fixturePickle();
        testProtocolTwoObjectGraph(pickle);
        testRpc2TwoSlots(pickle);
        testRejectUnsafeClass();
        testRejectBadMagic();
        System.out.println("RpycReaderSelfTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) throw new AssertionError("rpyc self-tests failed");
    }

    private static void testProtocolTwoObjectGraph(byte[] pickle) throws Exception {
        RpycPickleReader.ScriptData script = RpycPickleReader.readScript(pickle);
        check(script.statements().size() == 1, "one statement in synthetic script");
        Object value = script.statements().get(0);
        check(value instanceof RpycPickleReader.PyObject, "decoded object is inert");
        RpycPickleReader.PyObject say = (RpycPickleReader.PyObject) value;
        check(say.className().equals("renpy.ast.Say"), "preserves symbolic class name");
        check("m".equals(RpycPickleReader.fieldText(say, "who")), "reads 8-bit state dictionary key");
        check("synthetic line".equals(RpycPickleReader.fieldText(say, "what")), "reads Unicode state value");
        check(RpycPickleReader.fieldLong(say, "linenumber", -1) == 42, "reads integer state value");
    }

    private static void testRpc2TwoSlots(byte[] pickle) throws Exception {
        byte[] rpc2 = fixtureRpc2(pickle);
        List<RpycCompiledScriptReader.CompiledSlot> slots = RpycCompiledScriptReader.read(rpc2);
        check(slots.size() == 2, "reads both RPC2 slots");
        check(slots.get(0).number() == 1 && slots.get(1).number() == 2, "preserves slot IDs");
        check(slots.get(1).objects("renpy.ast.Say").size() == 1, "finds statement class in selected slot");
        check(RpycCompiledScriptReader.readSlot(rpc2, 2).number() == 2, "decodes only the requested slot");
        try {
            RpycCompiledScriptReader.readSlot(rpc2, 3);
            check(false, "rejects a missing requested slot");
        } catch (IOException expected) {
            check(expected.getMessage().contains("no slot 3"), "rejects a missing requested slot");
        }
        check(RpycCompiledScriptReader.summarize(slots).contains("renpy.ast.Say × 1"), "emits class-only summary");
    }

    private static void testRejectUnsafeClass() throws Exception {
        Pickle p = new Pickle();
        p.op(0x80); p.op(2); p.op('c'); p.raw("os\nsystem\n"); p.op(')'); p.op(0x81); p.op('.');
        try {
            RpycPickleReader.read(p.bytes());
            check(false, "rejects non-Ren'Py class construction");
        } catch (IOException expected) {
            check(expected.getMessage().contains("Non-Ren'Py"), "rejects non-Ren'Py class construction");
        }
        Pickle reduce = new Pickle();
        reduce.op(0x80); reduce.op(2); reduce.op('R'); reduce.op('.');
        try {
            RpycPickleReader.read(reduce.bytes());
            check(false, "rejects REDUCE");
        } catch (IOException expected) {
            check(expected.getMessage().contains("Unsupported pickle opcode"), "rejects REDUCE");
        }
    }

    private static void testRejectBadMagic() throws Exception {
        try {
            RpycContainerReader.read(new byte[64]);
            check(false, "rejects invalid RPC2 magic");
        } catch (IOException expected) {
            check(expected.getMessage().contains("RENPY RPC2"), "rejects invalid RPC2 magic");
        }
    }

    private static byte[] fixturePickle() {
        Pickle p = new Pickle();
        p.op(0x80); p.op(2);                       // PROTO 2
        p.op('}'); p.op('q'); p.op(1);             // metadata dict, memo 1
        p.op('('); p.shortText("version"); p.op('K'); p.op(1);
        p.shortText("key"); p.shortText("fixture"); p.op('u');
        p.op(']'); p.op('q'); p.op(2);             // statement list, memo 2
        p.op('c'); p.raw("renpy.ast\nSay\n"); p.op(')'); p.op(0x81); // NEWOBJ
        p.op('('); p.op('N'); p.op('}'); p.op('('); // state: (None, dict)
        p.shortText("who"); p.shortText("m");
        p.shortText("what"); p.unicode("synthetic line");
        p.shortText("linenumber"); p.op('J'); p.i32(42);
        p.op('u'); p.op('t'); p.op('b'); p.op('a'); // SETITEMS, TUPLE, BUILD, APPEND
        p.op(0x86); p.op('.');                    // TUPLE2, STOP
        return p.bytes();
    }

    private static byte[] fixtureRpc2(byte[] pickle) throws Exception {
        byte[] compressed = deflate(pickle);
        int offset1 = 46;
        int offset2 = offset1 + compressed.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("RENPY RPC2".getBytes(StandardCharsets.US_ASCII));
        le32(out, 1); le32(out, offset1); le32(out, compressed.length);
        le32(out, 2); le32(out, offset2); le32(out, compressed.length);
        le32(out, 0); le32(out, 0); le32(out, 0); // table terminator
        out.write(compressed); out.write(compressed);
        out.write(new byte[16]);                  // opaque trailing bytes
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(out)) { z.write(data); }
        return out.toByteArray();
    }
    private static void le32(ByteArrayOutputStream out, int n) {
        out.write(n); out.write(n >>> 8); out.write(n >>> 16); out.write(n >>> 24);
    }
    private static void check(boolean value, String name) {
        if (value) passed++; else { failed++; System.out.println("FAIL: " + name); }
    }

    private static final class Pickle {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void op(int op) { out.write(op); }
        void raw(String s) { out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1)); }
        void shortText(String s) {
            byte[] data = s.getBytes(StandardCharsets.ISO_8859_1);
            op('U'); op(data.length); out.writeBytes(data);
        }
        void unicode(String s) {
            byte[] data = s.getBytes(StandardCharsets.UTF_8);
            op('X'); i32(data.length); out.writeBytes(data);
        }
        void i32(int n) { op(n); op(n >>> 8); op(n >>> 16); op(n >>> 24); }
        byte[] bytes() { return out.toByteArray(); }
    }
}
