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

    @Test public void rejectsUntrustedAssetHashes() {
        VentoyAssets assets = loader();
        byte[] incorrectHash = new byte[32];
        assertThrows(IOException.class, () -> assets.boot(incorrectHash));
        assertThrows(IOException.class, () -> assets.core(incorrectHash));
        assertThrows(IOException.class, () -> assets.efi(incorrectHash));
        assertThrows(IOException.class, () -> assets.upcase(incorrectHash));
    }
}
