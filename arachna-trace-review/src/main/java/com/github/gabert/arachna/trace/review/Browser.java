package com.github.gabert.arachna.trace.review;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;

final class Browser {

    private Browser() {}

    /** Returns false when no browser could be started. */
    static boolean open(URI page) {
        try {
            if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return false;
            Desktop.getDesktop().browse(page);
            return true;
        } catch (IOException | UnsupportedOperationException noBrowser) {
            return false;
        }
    }
}
