#!/usr/bin/env python3
"""Writes the desktop's Inter: the app's own, without the pictographs it draws in one colour.

Skia takes a character from the first font that has it, so Inter's black heart would stand where the
phone shows the red one. Without it the system's emoji font is asked.

    uv run --with fonttools scripts/fonts/inter_desktop.py
"""

from pathlib import Path

from fontTools.ttLib import TTFont

APP = Path(__file__).resolve().parents[2] / "app/src"
PICTOGRAPHS = {0x23CF, 0x24C2, 0x25B6, 0x25C0, 0x2600, 0x2665, 0x26A0, 0x2764, 0x2B1C}

font = TTFont(APP / "main/res/font/inter_regular.ttf", recalcTimestamp=False)
for table in font["cmap"].tables:
    for character in PICTOGRAPHS:
        table.cmap.pop(character, None)
font.save(APP / "desktopMain/resources/font/inter_desktop.ttf")
