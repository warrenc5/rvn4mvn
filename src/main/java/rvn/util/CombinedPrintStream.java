package rvn.util;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * A PrintStream that tees every write to both the original console stream
 * and a file - build output is shown live and collected for the fail map.
 * Optionally strips ansi escape codes from the file copy so the log stays
 * plain while the console keeps its colours.
 *
 * @author wozza
 */
public class CombinedPrintStream extends PrintStream {

    public CombinedPrintStream(OutputStream console, OutputStream file) {
        this(console, file, false);
    }

    public CombinedPrintStream(OutputStream console, OutputStream file, boolean stripAnsi) {
        super(new Tee(console, stripAnsi ? new AnsiStripper(file) : file), true);
    }

    /** filters ansi escape sequences (ESC [ ... final-byte) byte by byte */
    static final class AnsiStripper extends OutputStream {

        private final OutputStream out;
        private boolean escape = false;

        AnsiStripper(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            if (escape) {
                // swallow until the sequence's final byte (0x40-0x7e)
                escape = !((b >= 0x40 && b <= 0x5a) || (b >= 0x61 && b <= 0x7a));
                return;
            }
            if (b == 0x1b) {
                escape = true;
                return;
            }
            out.write(b);
        }

        @Override
        public void write(byte[] buf, int off, int len) throws IOException {
            for (int i = off; i < off + len; i++) {
                write(buf[i]);
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    /** writes each byte to both destinations; IOExceptions are swallowed
     * like System.out so a broken file can't kill the console */
    private static final class Tee extends OutputStream {

        private final OutputStream console;
        private final OutputStream file;

        Tee(OutputStream console, OutputStream file) {
            this.console = console;
            this.file = file;
        }

        @Override
        public void write(int b) throws IOException {
            console.write(b);
            file.write(b);
        }

        @Override
        public void write(byte[] buf, int off, int len) throws IOException {
            console.write(buf, off, len);
            file.write(buf, off, len);
        }

        @Override
        public void flush() throws IOException {
            console.flush();
            file.flush();
        }

        @Override
        public void close() throws IOException {
            console.close();
            file.close();
        }
    }
}
