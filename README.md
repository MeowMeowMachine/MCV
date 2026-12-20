# MCV Fog

Server and client mod for the MCV game modes (Minecraft 1.21.1, NeoForge 21.1.268, Java 21).
It needs the mods of the MCV pack (TaCZ, ZeroContact, Curios, LR Tactical, GeckoLib and others); they are not part of this repository.

## Install

Put `mcvfog-<version>.jar` from the [latest release](../../releases/latest) into the `mods` folder of the MCV instance and remove the older `mcvfog` jar.
From then on the main menu shows a button when a newer release exists. A click downloads it from this repository, checks its SHA-256 and installs it for the next start.

## Build

`./gradlew build`. The build reads the pack's mod jars from `%APPDATA%/PrismLauncher/instances/MCV/minecraft/mods`.

## Licence and credits

Code: all rights reserved.
Sounds are real recordings, only cut, faded and changed in volume:

* Intro and ultimate sounds: see `src/main/resources/assets/mcvfog/sounds/CREDITS_intro.txt` (Wikimedia Commons, CC0 and CC BY).
* Map 2 film sounds: see `src/main/resources/assets/mcvfog/sounds/CREDITS_pass.txt` (freesound.org, CC0).
* `money`, `buy`, `bomb_beep`, `defuse_beep`, `bomb_planted`, `inhale`, `exhale`, `out_of_breath`, `round_lost`, `round_start`, `defuse_cut`, `plant_key1-4`: bigsoundbank.com (Joseph Sardin and others), CC0.
* `round_won`, `match_won`: "Short Theme [Rock/Metal]" by nene, CC0, opengameart.org.
