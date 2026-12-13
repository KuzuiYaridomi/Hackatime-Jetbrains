/* ==========================================================
File:        Heartbeat.java
Description: Stores coding activity waiting to be sent to the api.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import java.math.BigDecimal;

public class Heartbeat {
    public String entity;
    public String localFile;
    public Integer lineCount;
    public Integer lineNumber;
    public Integer cursorPosition;
    /** Lines added (+) / removed (-) by the human since the file's last heartbeat. */
    public Integer humanLineChanges;
    /** Lines added (+) / removed (-) by AI (agents, accepted completions) since the file's last heartbeat. */
    public Integer aiLineChanges;
    public BigDecimal timestamp;
    public Boolean isWrite;
    public Boolean isUnsavedFile;
    public String project;
    /** Root folder of the project the file belongs to (wakatime-cli --project-folder). */
    public String projectFolder;
    public String language;
    public String category;
    public String machineName;
    public String userAgent;
}
