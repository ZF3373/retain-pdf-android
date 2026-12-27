package com.retainpdf.android.ui

internal object InkIcons {
    val Undo = lineIcon("undo", 1.8f, listOf("M8 5 L3 10 L8 15 M4 10 H14 Q21 10 21 16 V19"))
    val Redo = lineIcon("redo", 1.8f, listOf("M16 5 L21 10 L16 15 M20 10 H10 Q3 10 3 16 V19"))
    val Camera = lineIcon("camera", 1.7f, listOf(
        "M3 8 Q3 6 5 6 H8 L10 3 H14 L16 6 H19 Q21 6 21 8 V18 Q21 20 19 20 H5 Q3 20 3 18 Z",
        "M12 9 a4 4 0 1 0 0 8 a4 4 0 1 0 0 -8",
    ))
    val Frame = lineIcon("select", 1.8f, listOf(
        "M4 8 V5 Q4 4 5 4 H8 M11 4 H13 M16 4 H19 Q20 4 20 5 V8 M20 11 V13 M4 11 V13",
        "M4 16 V19 Q4 20 5 20 H8 M11 20 H13 M14 13 L21 16 L18 17 L17 21 Z",
    ))
    val Mic = lineIcon("mic", 1.8f, listOf(
        "M9 6 a3 3 0 0 1 6 0 V11 a3 3 0 0 1 -6 0 Z M5 10 V11 a7 7 0 0 0 14 0 V10 M12 18 V21 M9 21 H15",
    ))
    val Eraser = lineIcon("eraser", 1.7f, listOf(
        "M9 20 L3.5 14.5 Q2.2 13.2 3.5 12 L12 3.5 Q13.3 2.2 14.6 3.5 L20.5 9.4 Q21.8 10.7 20.5 12 L12.5 20 Z",
        "M7 9 L15.5 17.5 M9 20 H21",
    ))
    val Pen = lineIcon("fountain", 1.65f, listOf(
        "M3 21 L6 8 L14 5 L19 10 L16 18 Z M14 5 L17 2 L22 7 L19 10 M3 21 L10 14",
        "M12.8 11.2 a2 2 0 1 0 -2.8 2.8 a2 2 0 1 0 2.8 -2.8",
    ))
    val Highlight = lineIcon("highlighter", 1.7f, listOf(
        "M12 18 L6 12 L15 3 L21 9 Z M7 13 L4 16 L8 20 L11 17 M6 18 L3 21 H8 M14 21 H21",
    ))
    val Pencil = lineIcon("pencil", 1.6f, listOf(
        "M3 21 L5 14 L16 3 Q17 2 18 3 L21 6 Q22 7 21 8 L10 19 Z M5 14 L10 19 M14 5 L19 10 M8 16 L16 8",
    ))
    val Picture = lineIcon("picture", 1.7f, listOf(
        "M5 4 H19 Q21 4 21 6 V18 Q21 20 19 20 H5 Q3 20 3 18 V6 Q3 4 5 4 Z M3 17 L9 11 L13 15 L16 12 L21 17",
        "M15 7 a1.5 1.5 0 1 0 0 3 a1.5 1.5 0 1 0 0 -3",
    ))
    val Box = lineIcon("pen-case", 1.7f, listOf(
        "M5 11 H19 L18 21 H6 Z M8 11 L6 5 L8 2 L11 4 L13 11 M14 11 L16 4 L20 5 L18 11 M9 15 H15",
    ))

    fun nib(nib: Nib) = when (nib) {
        Nib.PEN -> Pen
        Nib.HIGHLIGHTER -> Highlight
        Nib.PENCIL -> Pencil
    }
}
