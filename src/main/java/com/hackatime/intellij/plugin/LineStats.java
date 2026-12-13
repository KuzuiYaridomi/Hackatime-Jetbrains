/* ==========================================================
File:        LineStats.java
Description: Stores total lines in file and current cursor position.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;


public class LineStats {
    public Integer lineCount;
    public Integer lineNumber;
    public Integer cursorPosition;
    public Long updatedAt;

    public boolean isOK() {
        return lineCount != null && lineNumber != null && cursorPosition != null;
    }

    public boolean hasLineCount() {
        return lineCount != null;
    }
}
