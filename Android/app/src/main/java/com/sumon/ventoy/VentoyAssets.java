package com.sumon.ventoy;

import android.content.res.AssetManager;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.tukaani.xz.XZInputStream;

/** Loads packaged upstream assets against trusted decompressed SHA-256 values. */
final class VentoyAssets {
    private final AssetManager assets;

    VentoyAssets(AssetManager assets) {
        this.assets = java.util.Objects.requireNonNull(assets);
    }

    byte[] boot(byte[] hash) throws IOException {
        return load("ventoy/boot.img", 512, false, hash);
    }

    byte[] core(byte[] hash) throws IOException {
        return load("ventoy/core.img.xz", 2047 * 512, true, hash);
    }

    byte[] efi(byte[] hash) throws IOException {
        return load("ventoy/ventoy.disk.img.xz", 32 * 1024 * 1024, true, hash);
    }

    byte[] upcase(byte[] hash) throws IOException {
        byte[] table = load("ventoy/upcase.bin", 5836, false, hash);
        new ExfatUpcase(table);
        return table;
    }

    private byte[] load(String path, int size, boolean compressed, byte[] hash)
            throws IOException {
        if (hash == null || hash.length != 32)
            throw new IllegalArgumentException("Trusted SHA-256 required");
        byte[] expected = hash.clone();
        byte[] bytes = new byte[size];
        try (InputStream raw = assets.open(path);
             InputStream input = compressed ? new XZInputStream(raw, 65536) : raw) {
            int offset = 0;
            while (offset < size) {
                int n = input.read(bytes, offset, size - offset);
                if (n <= 0) throw new IOException("Truncated asset: " + path);
                offset += n;
            }
            if (input.read() != -1) throw new IOException("Oversized asset: " + path);
        }
        try {
            if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(bytes)))
                throw new IOException("Asset checksum mismatch: " + path);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        return bytes;
    }
}
