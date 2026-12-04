package com.directozfy.desktop;

import javafx.application.Application;

/** Lanzador: JavaFX exige que la clase principal no extienda Application al arrancar desde el classpath. */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        if (System.getProperty("directozfy.snapshot") == null) {
            BackgroundTray.primeMacDesktop();
        }
        Application.launch(DesktopApp.class, args);
    }
}
