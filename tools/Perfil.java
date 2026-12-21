import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Perfil de compilación que va dentro del APK (assets/art-profile/baseline.prof). Sin él, Android instala la app sin
 * compilar ("verify") y cada versión nueva se interpreta hasta que el teléfono la optimiza, alguna noche cargando.
 * Con él, desde Android 15 queda compilada al instalarla. Uso: java Perfil.java classes.dex baseline.prof
 * Formato 015 de ART (Android 12+), descrito en libprofile/profile/profile_compilation_info.cc: todos los métodos con
 * código de la app y de la parte de Kotlin que usa, marcados como frecuentes. LiteRT no: solo se usa al recortar una foto.
 */
public class Perfil {
    static ByteBuffer dex;

    static String type(int index) {
        int text = dex.getInt(dex.getInt(dex.getInt(0x44) + index * 4) * 4 + dex.getInt(0x3c));
        while (dex.get(text) < 0) text++; // el largo, en uleb128
        int from = ++text;
        while (dex.get(text) != 0) text++;
        byte[] b = new byte[text - from];
        dex.get(from, b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static int at;

    static int uleb() {
        int v = 0, shift = 0, b;
        do { b = dex.get(at++); v |= (b & 0x7f) << shift; shift += 7; } while ((b & 0x80) != 0);
        return v;
    }

    static ByteBuffer room(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }

    static byte[] zip(byte[] in) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(in); d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] part = new byte[8192];
        while (!d.finished()) out.write(part, 0, d.deflate(part));
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        byte[] raw = Files.readAllBytes(Path.of(args[0]));
        dex = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int types = dex.getInt(0x40), methods = dex.getInt(0x58), defs = dex.getInt(0x60), defsAt = dex.getInt(0x64);
        TreeSet<Integer> classes = new TreeSet<>(), hot = new TreeSet<>();
        for (int i = 0; i < defs; i++) {
            int def = defsAt + i * 32, type = dex.getInt(def);
            String name = type(type);
            if (!name.startsWith("Lcom/hwalux/") && !name.startsWith("Lkotlin/")) continue;
            classes.add(type);
            at = dex.getInt(def + 24);
            if (at == 0) continue;
            int statics = uleb(), fields = uleb(), direct = uleb(), virtual = uleb();
            for (int k = 0; k < statics + fields; k++) { uleb(); uleb(); }
            for (int part : new int[] { direct, virtual }) {
                int id = 0;
                for (int k = 0; k < part; k++) { id += uleb(); uleb(); if (uleb() != 0 && id < 65536) hot.add(id); }
            }
        }
        if (classes.isEmpty() || hot.isEmpty()) throw new IllegalStateException("El dex no tiene clases de la app");

        CRC32 crc = new CRC32(); crc.update(raw);
        byte[] key = "classes.dex".getBytes(StandardCharsets.US_ASCII);
        ByteBuffer files = room(2 + 12 + 2 + key.length);
        files.putShort((short) 1).putInt((int) crc.getValue()).putInt(types).putInt(methods).putShort((short) key.length).put(key);
        ByteBuffer cs = room(4 + classes.size() * 2);
        cs.putShort((short) 0).putShort((short) classes.size());
        int last = 0;
        for (int c : classes) { cs.putShort((short) (c - last)); last = c; }
        ByteBuffer ms = room(8 + hot.size() * 4);
        ms.putShort((short) 0).putInt(2 + hot.size() * 4).putShort((short) 1); // 1: método frecuente
        last = 0;
        for (int m : hot) { ms.putShort((short) (m - last)).putShort((short) 0); last = m; }

        byte[] zc = zip(cs.array()), zm = zip(ms.array());
        int head = 12 + 3 * 16;
        ByteBuffer out = room(head + files.capacity() + zc.length + zm.length);
        out.put(new byte[] { 'p', 'r', 'o', 0, '0', '1', '5', 0 }).putInt(3);
        out.putInt(0).putInt(head).putInt(files.capacity()).putInt(0);
        out.putInt(2).putInt(head + files.capacity()).putInt(zc.length).putInt(cs.capacity());
        out.putInt(3).putInt(head + files.capacity() + zc.length).putInt(zm.length).putInt(ms.capacity());
        out.put(files.array()).put(zc).put(zm);
        Files.write(Path.of(args[1]), out.array());
        System.out.println("Perfil: " + classes.size() + " clases, " + hot.size() + " métodos, " + out.capacity() + " bytes");
    }
}
