//usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21
//DEPS info.picocli:picocli:4.7.7

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.*;

/**
 * The published index follows the way the books are filed in Dropbox.
 * We gather notes from each book folder, write one AsciiDoc section per book,
 * and copy the source notes and their available HTML pages into the public tree.
 */
@Command(name = "ea_books", mixinStandardHelpOptions = true, version = "2026-11-30",
        description = "Generate book index for Netlify.")
class ea_books implements Callable<Integer> {
    // Dropbox lives in a different location on each machine.
    @Parameters(index = "0", description = "Dropbox folder.")
    Path root;
    @Option(names = "-f", description = "Public folder.")
    Path output = Path.of("public");
    @Option(names = "-o", description = "Index file to generate.")
    String index = "index.adoc";
    @Option(names = "-a", description = "Asciidoctor executable.")
    String asciidoctor = "asciidoctor";
    @Option(names = "--verbose", description = "Show sorting details for this month folder.")
    String verboseMonth = "";

    /**
     * A note has two names in the index. Its filename stem labels the link,
     * while the title from its text tells the reader what the link opens.
     */
    record Note(Path path, String name, String title, long modified) {
        /**
         * By convention, the rendered page sits beside its source and shares its filename stem.
         * This gives the index writer and the copy step the same destination for a note.
         */
        Path html() {
            return path.resolveSibling(name + ".html");
        }
    }

    /**
     * One nonempty code folder becomes one book. Dropping the folder’s final
     * {@code _code} gives us the heading and the name to look for among its notes.
     */
    record Book(String name, String month, List<Note> notes) {
        /**
         * The scan stores notes newest first, so the first note supplies the book’s
         * change date even when the most recent edit was to a supplementary note.
         */
        long modified() {
            return notes.getFirst().modified();
        }
    }

    /**
     * Read one directory level at a time. Starting in path order gives notes
     * with identical modification times a predictable order after sorting.
     */
    static List<Path> children(Path dir) throws IOException {
        try (var entries = Files.list(dir)) {
            return entries.sorted().toList();
        }
    }

    /**
     * Look at the first nonblank line for the opening AsciiDoc heading.
     * If it is missing, an ellipsis lets the note keep its place in the index.
     */
    static String title(Path path) throws IOException {
        try (var lines = Files.lines(path)) {
            return lines.map(String::strip).filter(s -> !s.isEmpty()).findFirst()
                    .filter(s -> s.startsWith("=")).map(s -> s.substring(1).strip()).orElse("...");
        }
    }

    /**
     * For the verbose listing, count time in 100-second units from a fixed
     * reference instant. These shorter numbers make nearby edits easier to compare.
     */
    static long shortTime(long modified) {
        return (modified - 1550000000000L) / 100000;
    }

    /**
     * Print a snapshot of the notes in their current order. The scan takes one
     * snapshot on either side of the sort so the two listings can be compared.
     */
    void debug(List<Note> notes, String label) {
        for (var note : notes) {
            System.out.println(shortTime(note.modified()) + " | /" + root.relativize(note.path()));
        }
        System.out.println(label);
    }

    /**
     * Walk the year and month folders to find books with AsciiDoc notes directly
     * inside them. Order the notes within each book first, then use each book’s
     * newest note to order the books across all months.
     */
    List<Book> scan() throws IOException {
        var books = new ArrayList<Book>();
        // Each book lives under a four-digit year and a YY-MM month.
        for (var year : children(root)) {
            if (!Files.isDirectory(year) || !year.getFileName().toString().matches("[0-9]{4}")) continue;
            for (var monthDir : children(year)) {
                String month = monthDir.getFileName().toString();
                if (!Files.isDirectory(monthDir) || !month.matches("[0-9]{2}-[0-9]{2}")) continue;
                for (var dir : children(monthDir)) {
                    String folder = dir.getFileName().toString();
                    if (!Files.isDirectory(dir) || !folder.endsWith("_code")) continue;
                    var notes = new ArrayList<Note>();
                    for (var path : children(dir)) {
                        String file = path.getFileName().toString();
                        if (!Files.isRegularFile(path) || !file.endsWith(".adoc")) continue;
                        notes.add(new Note(path, file.substring(0, file.length() - 5),
                                title(path), Files.getLastModifiedTime(path).toMillis()));
                    }
                    if (notes.isEmpty()) continue;
                    // The newest note determines both the displayed date and the book's position.
                    boolean verbose = month.equals(verboseMonth);
                    if (verbose) debug(notes, "-------------------^ before sort");
                    notes.sort(Comparator.comparingLong(Note::modified).reversed());
                    var book = new Book(folder.substring(0, folder.length() - 5), month, notes);
                    if (verbose) {
                        debug(notes, "===================^ after sort");
                        System.out.println("-------------------^ tstamp result: " + shortTime(book.modified()));
                    }
                    books.add(book);
                }
            }
        }
        books.sort(Comparator.comparingLong(Book::modified).reversed());
        return books;
    }

    /**
     * The public tree mirrors Dropbox, so the path below the Dropbox root doubles
     * as the link target. URI encoding keeps spaces in filenames inside the link.
     */
    String href(Note note) {
        return root.toAbsolutePath().toUri().relativize(note.html().toAbsolutePath().toUri()).toASCIIString();
    }

    /**
     * Give each book a heading and a dated list of notes. When one note carries
     * the book’s name, its page is also reachable from an icon beside the heading.
     */
    void writeIndex(Path target, List<Book> books) throws IOException {
        var date = DateTimeFormatter.ofPattern("dd-MMM-yy", Locale.ENGLISH).withZone(ZoneId.systemDefault());
        try (var writer = Files.newBufferedWriter(target)) {
            writer.write("""
                    = Reading Books on Programming
                    :icons: font
                    :toc: right

                    [NOTE]
                    ====
                    - https://ea-books.netlify.app/
                    - link:lit/_build/html/index.html[literate programs]
                    ====
                    """);
            for (var book : books) {
                writer.write("\n== " + book.name());
                // Only an exact match for the book name earns a shortcut in the heading.
                for (var note : book.notes()) {
                    if (note.name().equals(book.name())) {
                        writer.write(" icon:external-link[link=" + href(note) + ",alt=Open book]");
                        break;
                    }
                }
                writer.write("\n\n" + book.month() + ", changed: " + date.format(Instant.ofEpochMilli(book.modified())) + "\n\n");
                for (var note : book.notes()) {
                    writer.write("- link:" + href(note) + "[" + note.name() + "]: " + note.title() + "\n");
                }
            }
        }
    }

    /**
     * Recreate the source file’s relative path under the public folder. A note
     * and its rendered page will therefore be neighbors on the published site too.
     */
    void publish(Path source) throws IOException {
        Path destination = output.resolve(root.relativize(source));
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    /**
     * Build and render the index before copying the notes. Waiting for Asciidoctor
     * here lets the command return the renderer’s exit status if rendering fails.
     */
    public Integer call() throws Exception {
        System.out.println("Generate book index for Netlify");
        var books = scan();
        for (var book : books) {
            if (book.month().equals(verboseMonth)) System.out.println(book.month() + " : " + shortTime(book.modified()));
        }
        Path target = output.resolve(index);
        Files.createDirectories(target.toAbsolutePath().getParent());
        writeIndex(target, books);
        int status = new ProcessBuilder(asciidoctor, "-a", "docinfo", target.toString()).inheritIO().start().waitFor();
        if (status != 0) return status;
        System.out.println(index + " created and processed");
        for (var book : books) {
            for (var note : book.notes()) {
                publish(note.path());
                if (Files.isRegularFile(note.html())) publish(note.html());
            }
        }
        System.out.println("Dropbox documents copied to Netlify folder");
        return 0;
    }

    /**
     * Let picocli translate the shell arguments into a configured command and
     * pass its exit status back to the shell.
     */
    public static void main(String[] args) {
        System.exit(new CommandLine(new ea_books()).execute(args));
    }
}
