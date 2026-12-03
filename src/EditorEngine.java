import java.awt.desktop.OpenURIEvent;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile; // for file buffer
import java.util.ArrayList;
import java.util.Arrays;

final public class EditorEngine {

  private final EditHistory history;

  private String filePath;

  // private byte[] fileBuffer; retiring this to move ownership of file buffers
  // to OpInterpreter() entirely.
  private int previewBufferSize;

  private final long previewSeek;

  private byte defaultFill = (byte) 0;

  public EditorEngine(int previewBufferSize) {
    this.previewBufferSize = previewBufferSize;
    this.previewSeek = 0;
    this.history = new EditHistory();
  }
  public EditorEngine() { this(4096); }

  public boolean isFileFound() {
      if (this.filePath == null) {return false;}
      try (RandomAccessFile file = new RandomAccessFile(this.filePath,"r")) {
          return true;
      } catch (final IOException e) {
      e.printStackTrace();
      return false;
      }
    }

  public void hexLoad(final String filePath) {
    this.filePath = filePath;
    return;
  }

  private byte[] hexLoad(final int bufferSize, final String filePath, final long seek) {

    byte[] fb = {};

    try (RandomAccessFile file = new RandomAccessFile(filePath, "r")) {

      file.seek(seek);

      final int available = (int)Math.min(
          bufferSize,
          file.length() - seek); // handles EOF better than initial impl.

      fb = new byte[Math.max(0, available)]; // directly creates a new buffer
                                             // that is correctly sized.

      file.readFully(fb); // populates it as much as it can.
      // file.close(); //handled automaticall on scope escape

    } catch (final IOException e) {
      e.printStackTrace();
    }
    return fb; // return handle to new file buffer
  }

  public void readBuffer(int len, final byte[] fb) {
    len = Math.min(len,fb.length); //guard against out of bounds indexing
    for (int i = 0; i < len; i++) {
      final byte b = fb[i];
      System.out.printf("%02X ", b & 0xFF);
    }
    System.out.println();
  }

  public boolean isModified() {if (this.history.getHead()==-1) {return false;} else {return true;}}

  public long getFileSize() {
  if (this.filePath == null) {return 0;}

  try (RandomAccessFile file = new RandomAccessFile(this.filePath,"r")) {

    return file.length();

  } catch (final IOException e) {
    e.printStackTrace();
  }
  return 0;
  }

  public void setFill(final byte fill) {
    this.defaultFill = fill;
  }

  public void hexWrite(final long offset, final byte[] contents) {
    this.history.appendEdit(new Write(offset, contents));
  }

  public void hexInsert(final long offset, final byte[] contents) {
    this.history.appendEdit(new Insert(offset, contents)); //insert substring support
  }

  public void hexInsert(final long offset, final long size) {
    this.history.appendEdit(new Insert(offset,size,this.defaultFill));
  }

  public void hexInsert(final long offset, final long size, final byte fill) {
    this.history.appendEdit(new Insert(offset, size, fill));
  }

  public void hexDelete(final long offset, final long size) {
    this.history.appendEdit(new Delete(offset, size));
  }

  public void hexUndo() {this.history.undo();}
  public void hexRedo() {this.history.redo();}

  public PieceTable OpInterpreter(final long previewSeek) {
    return OpInterpreter(previewSeek, this.history.getHead(),this.previewBufferSize);
  }

  private long getPreviewFileSize() {
  return -1;
  }


  public PieceTable OpInterpreter(final long previewSeek, int historyHead, int previewBufferSize) {
    PieceTable pTable = new PieceTable();

    //initial fill
    long backedFileSize=0;

    try (RandomAccessFile file = new RandomAccessFile(this.filePath, "r")) {
      backedFileSize = file.length();
    } catch (final IOException e) {
      e.printStackTrace();
    }

    pTable.replaceRange(0,0,new Piece.OriginalPiece(0,backedFileSize,this.filePath)); // insert original backed material // if no file is found, nothing is inserted.

    for (int i = 0;i<=historyHead;i++) { // mulching time

      Edit edit = this.history.getEdit(i);
      long offset = edit.getOffset();
      long size = edit.getSize();

      //System.out.println("i: "+i+" offset: "+offset+" size: "+size);

      switch (edit.getType()) {

      case EditType.DELETE:
        pTable.replaceRange(offset,size,null);
        break;
      case EditType.INSERT:
        pTable.replaceRange(offset,0,new Piece.InsertPiece(0,size,(Insert) edit));
        break;
      case EditType.WRITE:
        pTable.replaceRange(offset,size,new Piece.WritePiece(0,size,(Write) edit));
        break;

      }
    }

    return pTable;
  }

  /**
   * Materializes the entire edited file (all edits applied) into a single
   * byte array. Full-file counterpart of generatePreview(), which only
   * materializes the window starting at previewSeek.
   *
   * @return the full contents of the edited file, or null if the pieces
   *         cannot be fully streamed (backing file unreadable, or the
   *         logical length exceeds what a byte[] can hold).
   */
  private byte[] materializePreview() {
    PieceTable pTable = this.OpInterpreter(0);
    long length = pTable.getLength();

    if (length == 0) {return new byte[0];}

    int capacity = (int) Math.min(length, Integer.MAX_VALUE - 8);
    if (length > capacity) {return null;} // byte[] can't hold it; fail explicitly rather than silently truncate

    byte[] out = new byte[capacity];

    long offset = 0; // running write position within out
    for (int i = 0; i < pTable.getPieces().size(); i++) {
      Piece p = pTable.getPiece(i);
      long size = p.getSize();
      if (size == 0) {continue;} // zero-size pieces carry nothing and can't be streamed
      byte[] source = p.streamBytes();
      if (source == null) {return null;} // backing file unreadable
      int toCopy = (int) Math.min(size, Math.min((long) source.length, capacity - offset));
      if (toCopy <= 0) {continue;}
      System.arraycopy(source, 0, out, (int) offset, toCopy);
      offset += size;
    }

    return out;
  }

  /**
   * Saves the current edited file to the given path.
   * The full preview is materialized, written to a temp file in the
   * destination's directory, then moved into place (atomic replace).
   *
   * @return 0 on success, -1 on failure.
   */
  public int hexSaveAs(final String path) {
    if (this.filePath == null) {return -1;}
    byte[] contents = materializePreview();
    if (contents == null) {return -1;}

    File dest = new File(path);
    File dir = dest.getParentFile() == null ? new File(".") : dest.getParentFile();
    File tmp = null;
    try {
      tmp = File.createTempFile(dest.getName(), ".hexsave", dir);
      try (RandomAccessFile out = new RandomAccessFile(tmp.getAbsolutePath(), "rw")) {
        out.write(contents);
      }
      if (!tmp.renameTo(dest)) {return -1;} // temp file is in the same directory, so cross-filesystem rename should not happen
      return 0;
    } catch (final IOException e) {
      e.printStackTrace();
      return -1;
    } finally {
      if (tmp != null && tmp.exists()) {tmp.delete();} // only survives if the rename failed
    }
  }

  public byte[] generatePreview(final long previewSeek) {

      // we have a compiled piece PieceTable
      // we have a file offset, previewSeek.

      //List<Piece> window = new ArrayList<>();

      PieceTable pTable = this.OpInterpreter(0);
      byte[] raw = new byte[(int) Math.min(this.previewBufferSize,pTable.getLength()-previewSeek)];

      long length = pTable.getLength();

      if (previewSeek < 0 || previewSeek >= length || this.previewBufferSize <= 0) {return raw;}

      long endIndex = Math.min(length,Math.addExact(previewSeek,this.previewBufferSize)) - 1;

      if (endIndex < previewSeek) {return raw;}

      int firstPieceIndex = pTable.findPieceIndex(previewSeek);
      int secondPieceIndex = pTable.findPieceIndex(endIndex);

      // we can create a sublist of the pieces that are within the buffer

      //System.out.println("Window indices: ["+previewSeek+","+endIndex+"]");
      //System.out.println("Piece indices: ["+firstPieceIndex+","+secondPieceIndex+"]");

      if (firstPieceIndex < 0 || secondPieceIndex < 0) {return raw;}

      //window = pTable.getPieces().subList(firstPieceIndex,secondPieceIndex+1);

      //System.out.println("Local Offset in First Piece: "+pTable.findLocalOffset(previewSeek));
      //System.out.println("Ending Offset in Last Piece: "+pTable.findLocalOffset(endIndex));
      System.out.println("Raw Buffer Length: "+raw.length); // raw buffer length matches gap betwen seek and eof up to 2GiB

      int rollingOffset = 0;

      //for beginning clipping, local offset and size is needed.
      Piece p = pTable.getPiece(firstPieceIndex);
      long firstLocalOffset = pTable.findLocalOffset(previewSeek);
      byte[] source = p.streamBytes(firstLocalOffset);
      int size = (int) Math.max(1,Math.min(Integer.MAX_VALUE-8,p.getSize()-firstLocalOffset));
      if (size > raw.length) {size = raw.length;}
      System.arraycopy(source,0,raw,rollingOffset,size); //file size crash fix
      rollingOffset += p.getSize()-firstLocalOffset;


      for (int i = firstPieceIndex+1; i <= secondPieceIndex; i++) {
      p = pTable.getPiece(i);
      source = p.streamBytes();
      size = (int) Math.max(1,Math.min(Integer.MAX_VALUE-8,p.getSize()));
      if (size+rollingOffset > raw.length) {size = raw.length-rollingOffset;}
      int backedIndex = (int) p.getBackedIndex();
      System.arraycopy(source,0,raw,rollingOffset,size);
      rollingOffset += p.getSize();
      }





      return raw.clone();
    }

  public void main(final String[] args) {

  EditorEngine e = new EditorEngine(64);

  e.hexLoad(args[0]);

  e.hexInsert(6, new byte[] {
    0x48, 0x41, 0x43, 0x4B, 0x45, 0x52,
    0x21, 0x21, 0x21
});
  e.hexWrite(5,new byte[] {0x64,0x64});
  e.hexInsert(6, new byte[] {
    0x00, 0x11, 0x22, 0x33,
    0x44, 0x55, 0x66, 0x77,
    (byte)0x88, (byte)0x99, (byte)0xAA, (byte)0xBB,
    (byte)0xCC, (byte)0xDD, (byte)0xEE, (byte)0xFF
});

  PieceTable pTable = e.OpInterpreter(0);
  System.out.println(pTable.getPieces().toString()+" Final Length: "+pTable.getLength());

  StringBuilder hex = new StringBuilder();
  byte[] buffer = e.generatePreview(Integer.parseInt(args[1]));

  for (int i = 0; i < buffer.length; i++) {
      if (i > 0) hex.append(",");
      hex.append(String.format("%02x", buffer[i] & 0xFF));
  }

  System.out.println(hex);


  return;
  }
  }
