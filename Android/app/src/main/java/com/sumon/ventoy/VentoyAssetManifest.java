package com.sumon.ventoy;

import android.content.res.AssetManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.json.JSONException;

/** Reads checksums packaged with the APK; authenticity depends on the trusted build. */
final class VentoyAssetManifest {
    private final byte[] boot, core, efi, upcase;
    private VentoyAssetManifest(byte[] boot, byte[] core, byte[] efi, byte[] upcase) {
        this.boot = boot; this.core = core; this.efi = efi; this.upcase = upcase;
    }
    byte[] bootHash() { return boot.clone(); }
    byte[] coreHash() { return core.clone(); }
    byte[] efiHash() { return efi.clone(); }

    byte[] upcaseHash() { return upcase.clone(); }

    static VentoyAssetManifest load(AssetManager assets) throws IOException {
        try (InputStream in = assets.open("ventoy/manifest.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n == 0 || out.size() + n > 16384)
                    throw new IOException("Invalid asset manifest size");
                out.write(buffer, 0, n);
            }
            JSONObject manifest = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            decode(manifest.getString("archive_sha256"));
            JSONObject entries = manifest.getJSONObject("assets");
            return new VentoyAssetManifest(hash(entries, "boot.img", 512),
                    hash(entries, "core.img.xz", 2047 * 512),
                    hash(entries, "ventoy.disk.img.xz", 32 * 1024 * 1024),
                    hash(entries, "upcase.bin", 5836));
        } catch (JSONException | IllegalArgumentException e) {
            throw new IOException("Invalid Ventoy asset manifest", e);
        }
    }

    private static byte[] hash(JSONObject entries, String name, int size)
            throws JSONException, IOException {
        JSONObject entry = entries.getJSONObject(name);
        if (entry.getLong("size") != size) throw new IOException("Asset size mismatch: " + name);
        return decode(entry.getString("sha256"));
    }

    private static byte[] decode(String hex) {
        if (!hex.matches("[0-9a-fA-F]{64}"))
            throw new IllegalArgumentException("Invalid SHA-256");
        byte[] result = new byte[32];
        for (int i = 0; i < result.length; i++)
            result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
}
