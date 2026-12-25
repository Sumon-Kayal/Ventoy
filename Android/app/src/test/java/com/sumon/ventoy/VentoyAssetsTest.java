package com.sumon.ventoy;

import android.content.res.AssetManager;
import java.io.IOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VentoyAssetsTest {
    private VentoyAssets loader() {
        return new VentoyAssets(RuntimeEnvironment.getApplication().getAssets());
    }

    @Test public void rejectsNullAssetManager() {
        assertThrows(NullPointerException.class, () -> new VentoyAssets(null));
    }

    @Test public void rejectsInvalidHashesBeforeOpeningAssets() {
        VentoyAssets assets = loader();
        for (byte[] hash : new byte[][] {null, new byte[31], new byte[33]}) {
            assertThrows(IllegalArgumentException.class, () -> assets.boot(hash));
            assertThrows(IllegalArgumentException.class, () -> assets.core(hash));
            assertThrows(IllegalArgumentException.class, () -> assets.efi(hash));
            assertThrows(IllegalArgumentException.class, () -> assets.upcase(hash));
        }
    }

    private void withBootFixture(byte[] payload, FixtureCheck check) throws Exception {
        java.nio.file.Path archive = java.nio.file.Files.createTempFile("ventoy-assets-", ".apk");
        try {
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(
                    java.nio.file.Files.newOutputStream(archive))) {
                zip.putNextEntry(new java.util.zip.ZipEntry("assets/ventoy/boot.img"));
                zip.write(payload);
                zip.closeEntry();
            }
            try (AssetManager manager = org.robolectric.util.ReflectionHelpers.callConstructor(
                    AssetManager.class)) {
                int cookie = org.robolectric.util.ReflectionHelpers.callInstanceMethod(manager,
                        "addAssetPath", org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                                String.class, archive.toString()));
                assertTrue("Fixture asset path was not loaded", cookie != 0);
                try (java.io.InputStream in = manager.open("ventoy/boot.img")) {
                    assertArrayEquals(payload, in.readAllBytes());
                }
                check.run(new VentoyAssets(manager));
            }
        } finally {
            java.nio.file.Files.deleteIfExists(archive);
        }
    }

    private interface FixtureCheck {
        void run(VentoyAssets assets) throws Exception;
    }

    private static byte[] sha256(byte[] bytes) throws Exception {
        return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    @Test public void acceptsValidBootAssetAndRejectsIncorrectHash() throws Exception {
        byte[] payload = new byte[512];
        withBootFixture(payload, assets -> {
            assertArrayEquals(payload, assets.boot(sha256(payload)));
            IOException failure = assertThrows(IOException.class, () -> assets.boot(new byte[32]));
            assertTrue(failure.getMessage().contains("Asset checksum mismatch"));
        });
    }

    @Test public void rejectsTruncatedBootAsset() throws Exception {
        byte[] payload = new byte[511];
        withBootFixture(payload, assets -> {
            IOException failure = assertThrows(IOException.class, () -> assets.boot(sha256(payload)));
            assertTrue(failure.getMessage().contains("Truncated asset"));
        });
    }

    @Test public void rejectsOversizedBootAsset() throws Exception {
        byte[] payload = new byte[513];
        withBootFixture(payload, assets -> {
            IOException failure = assertThrows(IOException.class, () -> assets.boot(sha256(payload)));
            assertTrue(failure.getMessage().contains("Oversized asset"));
        });
    }
}
