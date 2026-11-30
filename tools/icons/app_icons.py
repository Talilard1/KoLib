#!/usr/bin/env python3
"""
Writes KoLib's other app icons, one in each look's colours, chosen in Settings apart from the look (see
app/src/main/java/dev/kolib/app/ui/theme/AppIcons.kt): for each, a background and a foreground (the open book with its
ribbon) in app/src/main/res/drawable, and the adaptive icon putting them together in mipmap-anydpi-v26, with the
same one-colour layer as the usual icon for themed icons. The usual icon (white, with the book in dark walnut) and the
Bookcase one (the icon as it was, using splash_mark for its book) are kept as they are.

    python3 tools/icons/app_icons.py
"""
import os

RES = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src", "main", "res")

# name: (what it's for, background (centre, edge) or one colour, the book (top, bottom), the ribbon (top, bottom) or None
# for the book's own)
ICONS = {
    "light": ("the Light look: warm paper, ink and gold", ("#FFFBF7EF", "#FFEFE3CC"), ("#FFA8712A", "#FF6E4614"), None),
    "dark": ("the Dark look: gold on dark brown", ("#FF2A1B12", "#FF120B07"), ("#FFF0CE8E", "#FFC99650"), None),
    "oled": ("the OLED black look: gold on pure black", ("#FF000000",), ("#FFEDC583", "#FFC99650"), None),
    "bookcase_dark": ("the Bookcase, dark look: its shelves' wood, in the Dark look's gold", ("#FF6E4728", "#FF3B2415"), ("#FFF6D59A", "#FFE6BE78"), None),
    "clean_light": ("the Clean light look: white and soft grey, with blue", ("#FFFFFFFF", "#FFE8E9EF"), ("#FF2E74E8", "#FF0B4CB8"), None),
    "clean_dark": ("the Clean dark look: black and graphite, with blue", ("#FF202126", "#FF0B0B0D"), ("#FF7DB2FF", "#FF4C8DF6"), None),
    "manuscript": ("the Manuscript look: parchment, oxblood and gold leaf", ("#FFF7EDD8", "#FFE6D3A8"), ("#FFA3302A", "#FF6E1410"), ("#FFE2BE5A", "#FFB98E2A")),
    "romance": ("the Romance look: blush, rose and wine", ("#FFFDF1F4", "#FFF6D3DE"), ("#FFC04672", "#FF7E1F43"), None),
    "cinema": ("the Cinema look: black and red", ("#FF17171A", "#FF050506"), ("#FFFF6B72", "#FFD9262F"), None),
    "terminal": ("the Terminal look: green on black", ("#FF07130C", "#FF010302"), ("#FF7CFFAE", "#FF2BD86E"), None),
    "starship": ("the Starship look: steel-blue panels, with ice blue and amber lights", ("#FF22324B", "#FF0A0F18"), ("#FFD3E7FF", "#FF8FC2FF"), ("#FFFFCB8A", "#FFFFA94D")),
    "hologram": ("the Hologram look: pale blue light", ("#FF0B2036", "#FF030A14"), ("#FFDDF2FF", "#FF7CCBFF"), ("#FFA8FFF6", "#FF5FE6D8")),
    "relic": ("the Relic look: gunmetal and ember orange", ("#FF333A39", "#FF0F1211"), ("#FFFFB27A", "#FFF27A2E"), None),
}

BOOK = [
    ("M32,17 C25,11.5 15,10.5 6,12.5 V50 C15,48 25,49 32,54.5", "3.6", (6, 11, 32, 54.5)),
    ("M32,17 C39,11.5 49,10.5 58,12.5 V50 C49,48 39,49 32,54.5", "3.6", (32, 11, 58, 54.5)),
]
RIBBON = ("M44,12 V27 L47.5,24 L51,27 V11.6", "3.1", (44, 11.2, 51, 27))


def background(name, about, colours):
    if len(colours) == 1:
        fill = f'        android:fillColor="{colours[0]}"\n'
        inner = ""
    else:
        fill = ""
        inner = f"""        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="54"
                android:centerY="50"
                android:gradientRadius="62">
                <item android:offset="0" android:color="{colours[0]}" />
                <item android:offset="1" android:color="{colours[1]}" />
            </gradient>
        </aapt:attr>
"""
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- The background of the app icon in {about}. Written by tools/icons/app_icons.py. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
{fill}        android:pathData="M0,0h108v108h-108z"{">" if inner else " />"}
{inner}{"    </path>" if inner else ""}
</vector>
""".replace("\n\n</vector>", "\n</vector>")


def stroke(path, width, box, colours):
    x1, y1, x2, y2 = box
    return f"""        <path
            android:pathData="{path}"
            android:strokeWidth="{width}"
            android:strokeLineCap="round"
            android:strokeLineJoin="round">
            <aapt:attr name="android:strokeColor">
                <gradient android:type="linear" android:startX="{x1}" android:startY="{y1}" android:endX="{x2}" android:endY="{y2}">
                    <item android:offset="0" android:color="{colours[0]}" />
                    <item android:offset="1" android:color="{colours[1]}" />
                </gradient>
            </aapt:attr>
        </path>
"""


def foreground(about, book, ribbon):
    paths = "".join(stroke(p, w, b, book) for p, w, b in BOOK) + stroke(RIBBON[0], RIBBON[1], RIBBON[2], ribbon or book)
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- KoLib's mark, an open book with a ribbon, for the app icon in {about}. Written by tools/icons/app_icons.py.
     It sits inside the 66dp safe zone of the 108dp adaptive icon. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:translateX="25.200"
        android:translateY="24.525"
        android:scaleX="0.9"
        android:scaleY="0.9">
{paths}    </group>
</vector>
"""


def adaptive(background_name, foreground_name):
    return f"""<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/{background_name}" />
    <foreground android:drawable="@drawable/{foreground_name}" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""


def write(path, text):
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def main():
    drawable = os.path.join(RES, "drawable")
    mipmap = os.path.join(RES, "mipmap-anydpi-v26")
    for name, (about, bg, book, ribbon) in ICONS.items():
        write(os.path.join(drawable, f"ic_launcher_{name}_background.xml"), background(name, about, bg))
        write(os.path.join(drawable, f"ic_launcher_{name}_foreground.xml"), foreground(about, book, ribbon))
        write(os.path.join(mipmap, f"ic_launcher_{name}.xml"), adaptive(f"ic_launcher_{name}_background", f"ic_launcher_{name}_foreground"))
    # The icon as it was, for the Bookcase look: dark walnut and brass.
    write(os.path.join(drawable, "ic_launcher_bookcase_background.xml"), background("bookcase", "the Bookcase look: dark walnut, lighter in the middle (as the icon was before 3.6)", ("#FF46291A", "#FF1E120B")))
    write(os.path.join(mipmap, "ic_launcher_bookcase.xml"), adaptive("ic_launcher_bookcase_background", "splash_mark"))
    print(f"wrote {len(ICONS) + 1} icons")


if __name__ == "__main__":
    main()
