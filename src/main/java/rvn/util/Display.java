/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package rvn.util;
import rvn.project.NVV;

import static rvn.util.Ansi.ANSI_CYAN;
import static rvn.util.Ansi.ANSI_GREEN;
import static rvn.util.Ansi.ANSI_PURPLE;
import static rvn.util.Ansi.ANSI_RED;
import static rvn.util.Ansi.ANSI_RESET;
import static rvn.util.Ansi.ANSI_WHITE;
import static rvn.Globals.toBuild;

import rvn.Globals;

/**
 *
 * @author wozza
 */
public class Display {

    public static String displayFunction(NVV i) {
        return String.format(((toBuild.indexOf(i)) >= 0 ? (ANSI_RED + "*") : " ")
                + ANSI_GREEN + "%1$d " + ANSI_CYAN + "%2$s " + ANSI_PURPLE + "%3$s" + ANSI_RESET
                + ANSI_WHITE + " -> %4$s " + ANSI_RESET ,
                Globals.buildIndex.indexOf(i), i, Globals.buildArtifact.get(i),
                i.parent == null ? "none" : displayFunction(i.parent));
    }
}
