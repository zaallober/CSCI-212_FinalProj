import java.awt.*;
import java.awt.event.*;
import java.io.File;
import javax.swing.*;

/**
 * Swing front end for EditorEngine.
 * Only talks to the engine through its public API.
 */
public class HexGui extends JFrame {

  private static final int BYTES_PER_ROW = 16;
  private static final int ENGINE_BUFFER = 4096; // bytes the engine hands back per generatePreview call

  private EditorEngine engine;
  private boolean loaded = false;
  private File currentFile = null; // null for a "New" buffer that has no home yet

  // cursor state, all offsets are in the edited (preview) file
  private long cursor = 0;
  private long anchor = 0;       // selection runs between anchor and cursor
  private int pendingNibble = -1; // first hex digit typed, waiting on the second

  // cached page from the engine
  private byte[] page = new byte[0];
  private long pageSeek = 0;
  private long length = 0;

  private final HexView view = new HexView();
  private final JScrollBar scroll = new JScrollBar(JScrollBar.VERTICAL);
  private final JLabel status = new JLabel(" ");

  public HexGui() {
    super("Hex Editor");
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    addWindowListener(new WindowAdapter() {
      @Override public void windowClosing(WindowEvent e) { exitApp(); }
    });

    setLayout(new BorderLayout());
    add(view, BorderLayout.CENTER);
    add(scroll, BorderLayout.EAST);

    status.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
    add(status, BorderLayout.SOUTH);

    scroll.addAdjustmentListener(e -> { refresh(); });

    setJMenuBar(buildMenuBar());
    pack();
    setLocationRelativeTo(null);
    refresh();
  }

  // ---------------------------------------------------------------- menus

  private JMenuBar buildMenuBar() {
    int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    JMenuBar bar = new JMenuBar();

    JMenu file = new JMenu("File");
    file.add(item("New", KeyEvent.VK_N, mask, e -> doNew()));
    file.add(item("Load...", KeyEvent.VK_O, mask, e -> doLoad()));
    file.addSeparator();
    file.add(item("Save", KeyEvent.VK_S, mask, e -> doSave()));
    file.add(item("Save As...", KeyEvent.VK_S, mask | InputEvent.SHIFT_DOWN_MASK, e -> doSaveAs()));
    file.addSeparator();
    file.add(item("Exit", KeyEvent.VK_Q, mask, e -> exitApp()));

    JMenu edit = new JMenu("Edit");
    edit.add(item("Undo", KeyEvent.VK_Z, mask, e -> { if (loaded) { engine.hexUndo(); afterEdit(); } }));
    edit.add(item("Redo", KeyEvent.VK_Y, mask, e -> { if (loaded) { engine.hexRedo(); afterEdit(); } }));
    edit.addSeparator();
    edit.add(item("Insert...", KeyEvent.VK_I, mask, e -> doInsertDialog()));
    edit.add(item("Delete", KeyEvent.VK_DELETE, 0, e -> doDelete()));
    edit.addSeparator();
    edit.add(item("Go To Offset...", KeyEvent.VK_G, mask, e -> doGoTo()));
    edit.add(item("Set Default Fill...", KeyEvent.VK_F, mask, e -> doSetFill()));

    bar.add(file);
    bar.add(edit);
    return bar;
  }

  private JMenuItem item(String text, int key, int mods, ActionListener l) {
    JMenuItem m = new JMenuItem(text);
    m.setAccelerator(KeyStroke.getKeyStroke(key, mods));
    m.addActionListener(l);
    return m;
  }

  // ---------------------------------------------------------------- file actions

  private boolean confirmDiscard() {
    if (!loaded || !engine.isModified()) return true;
    int r = JOptionPane.showConfirmDialog(this,
        "You have unsaved edits. Discard them?", "Unsaved changes",
        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
    return r == JOptionPane.YES_OPTION;
  }

  private void startSession(String path, File f) {
    EditorEngine e = new EditorEngine(ENGINE_BUFFER); // fresh engine so the old history doesn't leak across files
    e.hexLoad(path);
    if (!e.isFileFound()) {
      JOptionPane.showMessageDialog(this, "Could not open " + path, "Load failed", JOptionPane.ERROR_MESSAGE);
      return;
    }
    engine = e;
    loaded = true;
    currentFile = f;
    cursor = 0;
    anchor = 0;
    pendingNibble = -1;
    scroll.setValue(0);
    afterEdit();
  }

  private void doNew() {
    if (!confirmDiscard()) return;
    try {
      // the engine always wants a backing path, so a "new" file is an empty temp file
      File tmp = File.createTempFile("hexnew", ".bin");
      tmp.deleteOnExit();
      startSession(tmp.getAbsolutePath(), null);
    } catch (java.io.IOException ex) {
      JOptionPane.showMessageDialog(this, ex.getMessage(), "New failed", JOptionPane.ERROR_MESSAGE);
    }
  }

  private void doLoad() {
    if (!confirmDiscard()) return;
    JFileChooser fc = new JFileChooser();
    if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
      File f = fc.getSelectedFile();
      startSession(f.getAbsolutePath(), f);
    }
  }

  private void doSave() {
    if (!loaded) return;
    if (currentFile == null) { doSaveAs(); return; }
    saveTo(currentFile);
  }

  private void doSaveAs() {
    if (!loaded) return;
    JFileChooser fc = new JFileChooser();
    if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
      saveTo(fc.getSelectedFile());
    }
  }

  /** The one spot to wire up once the engine has hexSaveAs / materializeEdits. */
  private void saveTo(File f) {
    // TODO: engine.hexSaveAs(f.getAbsolutePath()); then currentFile = f; refresh();
    JOptionPane.showMessageDialog(this,
        "Saving isn't hooked up yet, the engine has no hexSaveAs() so far.",
        "Not implemented", JOptionPane.INFORMATION_MESSAGE);
  }

  private void exitApp() {
    if (confirmDiscard()) { dispose(); System.exit(0); }
  }

  // ---------------------------------------------------------------- edit actions

  private void doInsertDialog() {
    if (!loaded) return;
    JTextField count = new JTextField("1", 8);
    JTextField fill = new JTextField("00", 4);
    JPanel p = new JPanel(new GridLayout(0, 2, 4, 4));
    p.add(new JLabel("Bytes to insert:")); p.add(count);
    p.add(new JLabel("Fill (hex):")); p.add(fill);
    int r = JOptionPane.showConfirmDialog(this, p, "Insert at offset " + hex(cursor),
        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
    if (r != JOptionPane.OK_OPTION) return;
    try {
      long n = Long.parseLong(count.getText().trim());
      int fv = Integer.parseInt(fill.getText().trim(), 16) & 0xFF;
      if (n <= 0) return;
      engine.hexInsert(cursor, n, (byte) fv);
      anchor = cursor;
      afterEdit();
    } catch (NumberFormatException ex) {
      JOptionPane.showMessageDialog(this, "Bad number.", "Insert", JOptionPane.ERROR_MESSAGE);
    }
  }

  private void doDelete() {
    if (!loaded) return;
    long lo = Math.min(cursor, anchor);
    long hi = Math.max(cursor, anchor);
    if (lo != hi) {
      engine.hexDelete(lo, hi - lo + 1); // selection is inclusive of the cursor byte
      cursor = lo;
    } else if (cursor < length) {
      engine.hexDelete(cursor, 1);
    } else {
      return;
    }
    anchor = cursor;
    afterEdit();
  }

  private void doGoTo() {
    if (!loaded) return;
    String s = JOptionPane.showInputDialog(this, "Offset (hex, or prefix with # for decimal):", "Go To", JOptionPane.PLAIN_MESSAGE);
    if (s == null) return;
    try {
      s = s.trim();
      long off = s.startsWith("#") ? Long.parseLong(s.substring(1)) : Long.parseLong(s.replace("0x", ""), 16);
      moveCursor(off, false);
    } catch (NumberFormatException ex) {
      JOptionPane.showMessageDialog(this, "Bad offset.", "Go To", JOptionPane.ERROR_MESSAGE);
    }
  }

  private void doSetFill() {
    if (!loaded) return;
    String s = JOptionPane.showInputDialog(this, "Default fill byte (hex):", "00");
    if (s == null) return;
    try {
      engine.setFill((byte) (Integer.parseInt(s.trim(), 16) & 0xFF));
    } catch (NumberFormatException ex) {
      JOptionPane.showMessageDialog(this, "Bad value.", "Fill", JOptionPane.ERROR_MESSAGE);
    }
  }

  private void typeNibble(int n) {
    if (!loaded) return;
    if (pendingNibble < 0) {
      pendingNibble = n;
      view.repaint();
      return;
    }
    byte b = (byte) ((pendingNibble << 4) | n);
    pendingNibble = -1;
    engine.hexWrite(cursor, new byte[] { b });
    cursor++;
    anchor = cursor;
    afterEdit();
  }

  // ---------------------------------------------------------------- cursor + refresh

  private void moveCursor(long pos, boolean extend) {
    if (!loaded) return;
    pos = Math.max(0, Math.min(pos, length)); // cursor may sit on EOF so you can append
    cursor = pos;
    if (!extend) anchor = pos;
    pendingNibble = -1;
    ensureVisible();
    refresh();
  }

  private void ensureVisible() {
    int rows = view.visibleRows();
    long row = cursor / BYTES_PER_ROW;
    long top = scroll.getValue();
    if (row < top) scroll.setValue((int) row);
    else if (row >= top + rows) scroll.setValue((int) (row - rows + 1));
  }

  /** Call after anything that changes the edit history. */
  private void afterEdit() {
    length = loaded ? engine.OpInterpreter(0).getLength() : 0;
    cursor = Math.max(0, Math.min(cursor, length));
    anchor = Math.max(0, Math.min(anchor, length));
    ensureVisible();
    refresh();
  }

  private void refresh() {
    if (!loaded) {
      page = new byte[0];
      length = 0;
      scroll.setValues(0, 1, 0, 1);
      status.setText("No file loaded. File > New or File > Load.");
      view.repaint();
      return;
    }
    length = engine.OpInterpreter(0).getLength();

    int rows = view.visibleRows();
    long totalRows = length / BYTES_PER_ROW + 1; // +1 so the EOF cursor always has a row
    scroll.setValues((int) Math.min(scroll.getValue(), Math.max(0, totalRows - 1)), rows, 0, (int) Math.max(rows, totalRows));

    pageSeek = (long) scroll.getValue() * BYTES_PER_ROW;
    // generatePreview blows up on a seek past the end, so guard it here
    page = (pageSeek < length) ? engine.generatePreview(pageSeek) : new byte[0];

    long selLo = Math.min(cursor, anchor);
    long selHi = Math.min(Math.max(cursor, anchor), length - 1); // EOF spot isn't a real byte
    String sel = (cursor != anchor && selHi >= selLo) ? "  sel " + (selHi - selLo + 1) + " bytes" : "";
    String val = (cursor < length) ? String.format("  value %02X", byteAt(cursor) & 0xFF) : "  EOF";
    status.setText("offset " + hex(cursor) + val + sel + "  length " + length
        + (engine.isModified() ? "  [modified]" : "")
        + (currentFile != null ? "  " + currentFile.getName() : "  (new)"));
    setTitle("Hex Editor" + (engine.isModified() ? " *" : ""));
    view.repaint();
  }

  /** Byte from the cached page, or 0 if it isn't in the page. */
  private byte byteAt(long off) {
    long i = off - pageSeek;
    return (i >= 0 && i < page.length) ? page[(int) i] : 0;
  }

  private boolean inPage(long off) {
    long i = off - pageSeek;
    return i >= 0 && i < page.length;
  }

  private static String hex(long v) { return String.format("%08X", v); }

  // ---------------------------------------------------------------- the actual hex view

  private class HexView extends JComponent {

    private final Font font = new Font(Font.MONOSPACED, Font.PLAIN, 14);
    private int charW, lineH, ascent;

    HexView() {
      setFont(font);
      setFocusable(true);
      setFocusTraversalKeysEnabled(false);
      setBackground(Color.WHITE);
      setOpaque(true);
      FontMetrics fm = getFontMetrics(font);
      charW = fm.charWidth('0');
      lineH = fm.getHeight() + 2;
      ascent = fm.getAscent();
      // 8 offset + 2 gap + 16*3 hex + 1 mid gap + 2 gap + 16 ascii
      setPreferredSize(new Dimension(charW * 78, lineH * 24));

      addMouseListener(new MouseAdapter() {
        @Override public void mousePressed(MouseEvent e) {
          requestFocusInWindow();
          long pos = hitTest(e.getX(), e.getY());
          if (pos >= 0) moveCursor(pos, e.isShiftDown());
        }
      });
      addMouseMotionListener(new MouseMotionAdapter() {
        @Override public void mouseDragged(MouseEvent e) {
          long pos = hitTest(e.getX(), e.getY());
          if (pos >= 0) moveCursor(pos, true);
        }
      });
      addMouseWheelListener(e -> scroll.setValue(scroll.getValue() + e.getWheelRotation() * 3));
      addComponentListener(new ComponentAdapter() {
        @Override public void componentResized(ComponentEvent e) { refresh(); }
      });

      addKeyListener(new KeyAdapter() {
        @Override public void keyPressed(KeyEvent e) {
          if (!loaded) return;
          boolean shift = e.isShiftDown();
          int rows = Math.max(1, visibleRows());
          switch (e.getKeyCode()) {
            case KeyEvent.VK_LEFT:      moveCursor(cursor - 1, shift); break;
            case KeyEvent.VK_RIGHT:     moveCursor(cursor + 1, shift); break;
            case KeyEvent.VK_UP:        moveCursor(cursor - BYTES_PER_ROW, shift); break;
            case KeyEvent.VK_DOWN:      moveCursor(cursor + BYTES_PER_ROW, shift); break;
            case KeyEvent.VK_PAGE_UP:   moveCursor(cursor - (long) rows * BYTES_PER_ROW, shift); break;
            case KeyEvent.VK_PAGE_DOWN: moveCursor(cursor + (long) rows * BYTES_PER_ROW, shift); break;
            case KeyEvent.VK_HOME:      moveCursor(e.isControlDown() ? 0 : cursor - cursor % BYTES_PER_ROW, shift); break;
            case KeyEvent.VK_END:       moveCursor(e.isControlDown() ? length : cursor - cursor % BYTES_PER_ROW + BYTES_PER_ROW - 1, shift); break;
            case KeyEvent.VK_DELETE:    doDelete(); break;
            case KeyEvent.VK_INSERT:
              engine.hexInsert(cursor, 1); // one byte of default fill at the cursor
              afterEdit();
              break;
            case KeyEvent.VK_ESCAPE:    pendingNibble = -1; anchor = cursor; refresh(); break;
          }
        }
        @Override public void keyTyped(KeyEvent e) {
          if (e.isControlDown() || e.isMetaDown() || e.isAltDown()) return;
          int d = Character.digit(e.getKeyChar(), 16);
          if (d >= 0) typeNibble(d);
        }
      });
    }

    int visibleRows() { return Math.max(1, Math.min(getHeight() / lineH, ENGINE_BUFFER / BYTES_PER_ROW)); }

    private int hexX(int col) { return charW * (10 + col * 3 + (col >= 8 ? 1 : 0)); }
    private int asciiX() { return charW * (10 + BYTES_PER_ROW * 3 + 1 + 2); }

    /** Returns the file offset under the pixel, or -1. */
    private long hitTest(int x, int y) {
      if (!loaded) return -1;
      long row = scroll.getValue() + Math.max(0, y / lineH);
      int col = -1;
      for (int c = 0; c < BYTES_PER_ROW; c++) {
        if (x >= hexX(c) && x < hexX(c) + charW * 3) { col = c; break; }
      }
      if (col < 0 && x >= asciiX()) col = Math.min(BYTES_PER_ROW - 1, (x - asciiX()) / charW);
      if (col < 0) return -1;
      return Math.min(length, row * BYTES_PER_ROW + col);
    }

    @Override protected void paintComponent(Graphics g0) {
      Graphics2D g = (Graphics2D) g0;
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setColor(getBackground());
      g.fillRect(0, 0, getWidth(), getHeight());
      g.setFont(font);

      // column header
      if (!loaded) {
        g.setColor(Color.GRAY);
        g.drawString("No file loaded.", 10, lineH);
        return;
      }

      long lo = Math.min(cursor, anchor);
      long hi = Math.max(cursor, anchor);
      long topRow = scroll.getValue();
      int rows = getHeight() / lineH + 1;

      for (int r = 0; r < rows; r++) {
        long rowStart = (topRow + r) * BYTES_PER_ROW;
        if (rowStart > length) break; // allow the one row that holds the EOF cursor
        int y = r * lineH;

        g.setColor(Color.GRAY);
        g.drawString(hex(rowStart), 0, y + ascent);

        for (int c = 0; c < BYTES_PER_ROW; c++) {
          long off = rowStart + c;
          boolean eof = off >= length;
          boolean selected = !eof && lo != hi && off >= lo && off <= hi;
          boolean isCursor = off == cursor;

          int hx = hexX(c);
          int ax = asciiX() + c * charW;

          if (selected) {
            g.setColor(new Color(180, 205, 255));
            g.fillRect(hx, y, charW * 2, lineH);
            g.fillRect(ax, y, charW, lineH);
          }
          if (isCursor) {
            g.setColor(new Color(255, 220, 120));
            g.fillRect(hx, y, charW * 2, lineH);
            g.fillRect(ax, y, charW, lineH);
          }
          if (eof || !inPage(off)) continue;

          int b = byteAt(off) & 0xFF;
          g.setColor(Color.BLACK);
          String h = isCursor && pendingNibble >= 0
              ? Integer.toHexString(pendingNibble).toUpperCase() + "_"
              : String.format("%02X", b);
          g.drawString(h, hx, y + ascent);

          char ch = (b >= 0x20 && b < 0x7F) ? (char) b : '.';
          g.setColor(ch == '.' ? Color.GRAY : Color.BLACK);
          g.drawString(String.valueOf(ch), ax, y + ascent);
        }
      }
    }
  }

  // ---------------------------------------------------------------- entry point

  public static void main(String[] args) {
    SwingUtilities.invokeLater(() -> {
      HexGui gui = new HexGui();
      gui.setVisible(true);
      if (args.length > 0) gui.startSession(new File(args[0]).getAbsolutePath(), new File(args[0]));
    });
  }
}