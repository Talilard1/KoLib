#!/usr/bin/env python3
"""
What Android shows while KoLib starts, in each look (see ui/theme/StartingScreen.kt), written as themes.

For each look there are two, both just a colour, with no icon to clash with the opening animation: Open (the dark the
opening begins from, in that look's colours, for when the opening plays each time) and Look (the look's own background,
for when it doesn't, so the app carries straight on from it). KoLib tells Android which to show from the next start on
(Android 13 and later). Before it has, and before Android 13, Android shows Theme.KoLib.Starting: plain black.

The colours are the looks' own (ui/theme/Theme.kt and Looks.kt, ui/opening/OpeningLooks.kt); StartingScreenTest checks
they still are. Run from the repository's top folder: python3 tools/icons/starting_screens.py
"""
import os

RES = os.path.join("app", "src", "main", "res")

# Each look (ThemeChoice): its name in the styles, the opening's dark, and the look's background (by day and, for System
# default, by night).
LOOKS = [
    # name,          open (night),  background,   night background
    ("System",       "#FF1E120B",  "#FFFBF7EF",  "#FF1A110B"),
    ("Light",        "#FF1E120B",  "#FFFBF7EF",  None),
    ("Dark",         "#FF1E120B",  "#FF1A110B",  None),
    ("Oled",         "#FF000000",  "#FF000000",  None),
    ("Bookcase",     "#FF170D06",  "#FF2A1B12",  None),
    ("BookcaseDark", "#FF1E120B",  "#FF1A110B",  None),
    ("CleanLight",   "#FF0A0D14",  "#FFF3F3F6",  None),
    ("CleanDark",    "#FF0A0D14",  "#FF0B0B0D",  None),
    ("Manuscript",   "#FF1C0806",  "#FFF2E6CC",  None),
    ("Romance",      "#FF1E0710",  "#FFFCF2F1",  None),
    ("Cinema",       "#FF080506",  "#FF0A0A0C",  None),
    ("Terminal",     "#FF020604",  "#FF030806",  None),
    ("Starship",     "#FF070B13",  "#FF0A0F18",  None),
    ("Hologram",     "#FF02070F",  "#FF030A14",  None),
    ("Relic",        "#FF0C0E0D",  "#FF0F1211",  None),
]

BLACK = "#FF000000"
HEAD = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Written by tools/icons/starting_screens.py: change it there. -->\n'


def colour_name(name, kind):
    return "starting_%s_%s" % (kind, "".join("_" + c.lower() if c.isupper() else c for c in name).lstrip("_"))


def main():
    base, v31, colours, night = [], [], [], []
    base.append('    <!-- While KoLib starts, before it has told Android which look\'s to show (or before Android 13): black. -->')
    base.append('    <style name="Theme.KoLib.Starting">\n        <item name="android:windowBackground">@color/starting_black</item>\n    </style>')
    base.append('    <!-- What KoLib asked for before 3.6 with the opening off: black now too. -->')
    base.append('    <style name="Theme.KoLib.Starting.Mark" />')
    # Names with dots take the style before the last dot as theirs: these two have to be there.
    base.append('    <style name="Theme.KoLib.Starting.Open" />')
    base.append('    <style name="Theme.KoLib.Starting.Look" />')
    v31.append('    <style name="Theme.KoLib.Starting">\n'
               '        <item name="android:windowBackground">@color/starting_black</item>\n'
               '        <item name="android:windowSplashScreenBackground">@color/starting_black</item>\n'
               '        <item name="android:windowSplashScreenAnimatedIcon">@drawable/splash_blank</item>\n'
               '    </style>')
    colours.append('    <color name="starting_black">%s</color>' % BLACK)
    for name, open_, bg, bg_night in LOOKS:
        oc, lc = colour_name(name, "open"), colour_name(name, "look")
        colours.append('    <color name="%s">%s</color>' % (oc, open_))
        colours.append('    <color name="%s">%s</color>' % (lc, bg))
        if bg_night:
            night.append('    <color name="%s">%s</color>' % (lc, bg_night))
        for kind, colour in (("Open", oc), ("Look", lc)):
            style = "Theme.KoLib.Starting.%s.%s" % (kind, name)
            base.append('    <style name="%s">\n        <item name="android:windowBackground">@color/%s</item>\n    </style>' % (style, colour))
            v31.append('    <style name="%s">\n'
                       '        <item name="android:windowBackground">@color/%s</item>\n'
                       '        <item name="android:windowSplashScreenBackground">@color/%s</item>\n'
                       '        <item name="android:windowSplashScreenAnimatedIcon">@drawable/splash_blank</item>\n'
                       '    </style>' % (style, colour, colour))

    def write(path, lines):
        with open(path, "w", encoding="utf-8") as f:
            f.write(HEAD + "<resources>\n" + "\n".join(lines) + "\n</resources>\n")

    write(os.path.join(RES, "values", "themes_starting.xml"), base)
    write(os.path.join(RES, "values-v31", "themes.xml"), [
        '    <!-- What Android shows while KoLib starts (Android 12 and later): just a colour, the dark the opening begins',
        '         from or the look\'s background. See values/themes_starting.xml and ui/theme/StartingScreen.kt. -->',
    ] + v31)
    write(os.path.join(RES, "values", "colors_starting.xml"), colours)
    write(os.path.join(RES, "values-night", "colors_starting.xml"), night)


if __name__ == "__main__":
    main()
