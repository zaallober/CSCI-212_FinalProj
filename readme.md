# Operation Based Hex Editor

CSCI-212 final project. A hex editor written in Java with a Swing GUI.

The original file is never changed while you edit. Every write, insert and delete is stored as an operation in an edit history. The engine replays those operations on top of the original file (using a piece table) to build what you see on screen. That is also how undo and redo work, the program just moves a head back and forward along the history.

## Requirements

Java 21 or newer. Check with `java -version`.

## Build and run

Put all the .java files in one folder (here it is `src`), then from the project root:

```
javac -d out src/*.java
java -cp out HexGui
```

You can also open a file right away:

```
java -cp out HexGui path/to/file.bin
```

## Using it

File menu:
- New: starts an empty buffer
- Load: opens a file
- Save / Save As: see known issues

Edit menu:
- Undo (Ctrl+Z), Redo (Ctrl+Y)
- Insert (Ctrl+I): insert a number of bytes at the cursor with a fill value
- Delete: removes the selection, or the byte under the cursor
- Go To Offset (Ctrl+G): type a hex offset, or put # in front for decimal
- Set Default Fill (Ctrl+F): fill byte used by the Insert key

In the hex view:
- Click or use the arrow keys to move the cursor
- Page Up / Page Down to move a screen at a time
- Home / End for the start and end of a row, Ctrl+Home / Ctrl+End for the start and end of the file
- Shift with any movement key, or click and drag, to select
- Type hex digits (0-9, A-F) to overwrite bytes, two digits per byte
- Insert key adds one byte of the default fill at the cursor
- Delete key removes bytes
- Esc clears the selection and any half typed byte
- Mouse wheel scrolls

The bar at the bottom shows the cursor offset, the byte value, the selection size, the file length and whether there are unsaved edits.

## Files

- `HexGui.java`: the window, menus and hex view
- `EditorEngine.java`: the public API the GUI calls (load, write, insert, delete, undo, redo, preview)
- `EditHistory.java`, `Edit.java`: the list of operations and the head used for undo and redo
- `PieceTable.java`, `Piece.java`: builds the edited view of the file out of pieces of the original file and the edits

## Known issues

- Save and Save As do nothing yet. The engine does not have a `hexSaveAs` method, so edits only live in memory. Once it exists, `saveTo()` in `HexGui.java` is the one place to hook it up.
- Each time the view refreshes, the engine reads the rest of the current piece into memory. This is fine for normal files but will be slow on very large ones.