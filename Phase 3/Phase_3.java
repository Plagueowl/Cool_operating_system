import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

public class Phase_3 {
    private static final int FRAME_SIZE = 10;
    private static final int VIRTUAL_PAGES = 10;
    private static final int RAM_FRAMES = 30;
    private static final int DRUM_TRACKS = 50;
    private static final int DRUM_INPUT_CAPACITY = DRUM_TRACKS - 1;
    private static final int BUFFERS = 10;
    private static final int QUANTUM = 9;
    private static final int CARD_WIDTH = 40;
    private static final String EMPTY = "@@@@";

    public static void main(String[] args) throws IOException {
        boolean animate = args.length > 0 && args[0].equals("--animate");
        if (args.length > (animate ? 2 : 3) || (args.length > 0 && args[0].startsWith("--") && !animate)) {
            System.err.println("Usage: java Phase_3.java [input [output [state]] | --animate [input]]");
            return;
        }

        Path input = Path.of(animate ? (args.length == 2 ? args[1] : "input3.txt")
                : (args.length > 0 ? args[0] : "input3.txt"));
        List<String> lines = Files.readAllLines(input);
        if (animate) {
            SwingUtilities.invokeLater(() -> new Player(input, lines).setVisible(true));
            return;
        }

        Path output = Path.of(args.length >= 2 ? args[1] : "out3.txt");
        Path state = args.length == 3 ? Path.of(args[2]) : args.length < 2 ? Path.of("state.txt") : null;
        requireDistinct(input, output);
        if (state != null) {
            requireDistinct(input, state);
            requireDistinct(output, state);
        }
        Machine machine = new Machine(lines, state != null);
        try (BufferedWriter printer = openOutput(output, args.length < 2);
                Writer trace = state == null ? Writer.nullWriter() : openOutput(state, args.length < 2)) {
            while (!machine.finished) {
                machine.tick();
                printer.write(machine.emitted);
                trace.write(machine.trace);
            }
        }
    }

    private static BufferedWriter openOutput(Path path, boolean append) throws IOException {
        return append ? Files.newBufferedWriter(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                : Files.newBufferedWriter(path);
    }

    private static void requireDistinct(Path first, Path second) throws IOException {
        if (first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize())
                || (Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second))) {
            throw new IOException("Input, output and state must use different files.");
        }
    }

    private enum Kind { START, PROGRAM, DATA_MARK, DATA, END, REJECT }
    private enum Place { READER, LOAD, READY, CPU, IO, TERMINATE, PRINTER, DONE }
    private enum Result {
        OK("Terminated Successfully"),
        DATA("Out of Data"),
        LINE("Line limit exceeded"),
        TIME("Time Limit Exceeded"),
        OPCODE("OP code error"),
        OPERAND("Operand Error"),
        PAGE("Invalid Page fault"),
        DECK("Invalid job deck");

        final String text;

        Result(String text) {
            this.text = text;
        }
    }

    private static final class Job {
        final int serial;
        final String name;
        final int ttl;
        final int tll;
        final int[] pages = new int[VIRTUAL_PAGES];
        final List<Integer> tracks = new ArrayList<>();
        final Deque<String> printLines = new ArrayDeque<>();
        int programCount, dataCount, loaded, dataRead, ic, ttc, llc;
        int tableFrame = -1;
        boolean flag;
        String register = EMPTY;
        String ir = EMPTY;
        int si, pi, ti;
        Result result;
        String issue = "";
        Place place = Place.READER;

        Job(int serial, String name, int ttl, int tll) {
            this.serial = serial;
            this.name = name;
            this.ttl = ttl;
            this.tll = tll;
            Arrays.fill(pages, -1);
        }
    }

    private static final class Card {
        final Job job;
        final Kind kind;
        final String text;
        final int index;

        Card(Job job, Kind kind, String text, int index) {
            this.job = job;
            this.kind = kind;
            this.text = text;
            this.index = index;
        }
    }

    private static final class Deck {
        final List<Card> cards = new ArrayList<>();
        int serial;

        Deck(List<String> lines) {
            Job job = null;
            List<Card> pending = new ArrayList<>();
            boolean data = false;
            for (int line = 0; line < lines.size(); line++) {
                String text = lines.get(line);
                int number = line + 1;
                if (text.startsWith("$AMJ")) {
                    if (job != null) {
                        reject(job, job.issue.isEmpty() ? "Missing $END before card " + number : job.issue);
                    }
                    pending.clear();
                    data = false;
                    if (text.length() >= 16 && digits(text.substring(4, 16))) {
                        job = new Job(++serial, text.substring(4, 8),
                                Integer.parseInt(text.substring(8, 12)), Integer.parseInt(text.substring(12, 16)));
                        pending.add(new Card(job, Kind.START, text, 0));
                    } else {
                        job = new Job(++serial, "Card " + number, 0, 0);
                        job.issue = "Invalid $AMJ header";
                    }
                } else if (job == null) {
                    if (!text.isBlank()) {
                        job = new Job(++serial, "Card " + number, 0, 0);
                        job.issue = "Expected $AMJ";
                        if (text.startsWith("$END")) {
                            reject(job, job.issue);
                            job = null;
                        }
                    }
                } else if (text.startsWith("$END")) {
                    if (!job.issue.isEmpty()) {
                        reject(job, job.issue);
                    } else if (!data || job.programCount == 0) {
                        reject(job, "Missing $DTA or program cards");
                    } else if (job.programCount > VIRTUAL_PAGES || job.programCount + job.dataCount >= DRUM_INPUT_CAPACITY) {
                        reject(job, "Job exceeds program page or drum capacity");
                    } else {
                        pending.add(new Card(job, Kind.END, text, 0));
                        cards.addAll(pending);
                    }
                    job = null;
                    pending.clear();
                } else if (job.issue.isEmpty()) {
                    if (text.startsWith("$DTA") && !data) {
                        pending.add(new Card(job, Kind.DATA_MARK, text, 0));
                        data = true;
                    } else if (text.startsWith("$") && !data) {
                        job.issue = "Unexpected control card " + number;
                    } else if (data) {
                        pending.add(new Card(job, Kind.DATA, text, job.dataCount++));
                    } else {
                        pending.add(new Card(job, Kind.PROGRAM, text, job.programCount++));
                    }
                }
            }
            if (job != null) {
                reject(job, job.issue.isEmpty() ? "Missing $END at end of file" : job.issue);
            }
        }

        private void reject(Job job, String issue) {
            job.issue = issue;
            cards.add(new Card(job, Kind.REJECT, "", 0));
        }
    }

    private static final class Storage {
        final String[][] words;
        final Job[] owners;
        int used;

        Storage(int size) {
            words = new String[size][FRAME_SIZE];
            owners = new Job[size];
            for (String[] frame : words) Arrays.fill(frame, EMPTY);
        }

        int takeRandom(Job owner) {
            int free = owners.length - used;
            if (free == 0) throw new IllegalStateException("Storage capacity exceeded");
            int choice = ThreadLocalRandom.current().nextInt(free);
            for (int frame = 0; frame < owners.length; frame++) {
                if (owners[frame] == null && choice-- == 0) {
                    owners[frame] = owner;
                    used++;
                    return frame;
                }
            }
            throw new IllegalStateException("Storage capacity exceeded");
        }

        void release(int frame) {
            if (owners[frame] == null) throw new IllegalStateException("Frame already released");
            owners[frame] = null;
            used--;
            Arrays.fill(words[frame], EMPTY);
        }

        void copyFrom(Storage source, int from, int to) {
            System.arraycopy(source.words[from], 0, words[to], 0, FRAME_SIZE);
        }

        void writeCard(int frame, String text, boolean program) {
            int padding = text.indexOf('@');
            int end = Math.min(CARD_WIDTH, padding < 0 ? text.length() : padding);
            String[] block = words[frame];
            Arrays.fill(block, EMPTY);
            for (int offset = 0, word = 0; offset < end && word < FRAME_SIZE; word++) {
                int next = Math.min(offset + (program && text.charAt(offset) == 'H' ? 1 : 4), end);
                String value = text.substring(offset, next);
                block[word] = value + EMPTY.substring(value.length());
                offset = next;
            }
        }

        String line(int frame) {
            StringBuilder text = new StringBuilder(CARD_WIDTH);
            for (String word : words[frame]) {
                for (int i = 0; i < word.length(); i++) {
                    char value = word.charAt(i);
                    if (value != '@') text.append(value);
                }
            }
            return text.toString();
        }
    }

    private static final class Request {
        final Job job;
        final int frame;
        final boolean print;
        final boolean timedOut;

        Request(Job job, int frame, boolean print, boolean timedOut) {
            this.job = job;
            this.frame = frame;
            this.print = print;
            this.timedOut = timedOut;
        }
    }

    private static final class PrintRecord {
        final Job job;
        final String text;
        final boolean last;

        PrintRecord(Job job, String text, boolean last) {
            this.job = job;
            this.text = text;
            this.last = last;
        }
    }

    private static final class Channel {
        final int duration;
        int remaining;
        String label = "Idle";
        Runnable operation;

        Channel(int duration) {
            this.duration = duration;
        }

        boolean idle() {
            return operation == null;
        }

        void start(String description, Runnable action) {
            label = description;
            remaining = duration;
            operation = action;
        }

        void tick() {
            if (idle() || --remaining != 0) return;
            Runnable completion = operation;
            operation = null;
            label = "Idle";
            completion.run();
        }
    }

    private static final class Machine {
        final Deck deck;
        final boolean logState;
        final Storage ram = new Storage(RAM_FRAMES);
        final Storage drum = new Storage(DRUM_TRACKS);
        final Deque<Card> input = new ArrayDeque<>();
        final Deque<Job> load = new ArrayDeque<>();
        final Deque<Job> ready = new ArrayDeque<>();
        final Deque<Request> io = new ArrayDeque<>();
        final Deque<Job> terminate = new ArrayDeque<>();
        final Deque<PrintRecord> output = new ArrayDeque<>();
        final Map<Integer, Job> jobs = new LinkedHashMap<>();
        final Channel reader = new Channel(5);
        final Channel printer = new Channel(5);
        final Channel drumChannel = new Channel(2);
        Job cpu;
        int outputTrack = -1;
        PrintRecord printing;
        int resident, slice, cursor, time;
        boolean finished;
        String lastCard = "";
        String emitted = "";
        String trace = "";
        String event = "Ready to read the deck";

        Machine(List<String> lines, boolean logState) {
            deck = new Deck(lines);
            this.logState = logState;
        }

        void tick() {
            time++;
            emitted = trace = "";
            event = "Waiting for work";
            printer.tick();
            reader.tick();
            drumChannel.tick();
            if (cpu == null && !ready.isEmpty()) {
                cpu = ready.removeFirst();
                cpu.place = Place.CPU;
                slice = 0;
                event = "Dispatched job " + cpu.name;
            } else if (cpu != null) {
                execute(cpu);
                if (cpu != null && ++slice == QUANTUM) {
                    event = "Time slice ended for job " + cpu.name;
                    makeReady(cpu);
                    cpu = null;
                }
            }
            startPrinter();
            startDrum();
            startReader();
            finished = cursor == deck.cards.size() && reader.idle() && printer.idle()
                    && drumChannel.idle() && input.isEmpty() && load.isEmpty() && ready.isEmpty()
                    && io.isEmpty() && terminate.isEmpty() && output.isEmpty()
                    && cpu == null && outputTrack < 0;
            if (finished) event = "Deck complete";
        }

        private int buffersUsed() {
            return input.size() + output.size() + (reader.idle() ? 0 : 1) + (printing == null ? 0 : 1);
        }

        private void startReader() {
            if (!reader.idle() || cursor == deck.cards.size() || buffersUsed() >= BUFFERS - 1) return;
            Card card = deck.cards.get(cursor++);
            jobs.putIfAbsent(card.job.serial, card.job);
            reader.start(card.job.name + "  " + card.kind, () -> {
                lastCard = card.text;
                input.addLast(card);
            });
        }

        private void startPrinter() {
            if (!printer.idle() || output.isEmpty()) return;
            printing = output.removeFirst();
            printer.start("Job " + printing.job.name, () -> {
                emitted = printing.text;
                if (printing.last) {
                    printing.job.place = Place.DONE;
                    jobs.remove(printing.job.serial);
                }
                printing = null;
            });
        }

        private void startDrum() {
            if (!drumChannel.idle()) return;
            if (outputTrack >= 0) {
                int track = outputTrack;
                Job job = drum.owners[track];
                drumChannel.start("Save line " + job.name, () -> {
                    job.printLines.addLast(drum.line(track));
                    drum.release(track);
                    outputTrack = -1;
                });
            } else if (!terminate.isEmpty() && buffersUsed() < BUFFERS) {
                Job job = terminate.peekFirst();
                String task = job.printLines.isEmpty() ? "Spool result " : "Spool line ";
                drumChannel.start(task + job.name, () -> spoolResult(job));
            } else if (!io.isEmpty()) {
                Request request = io.peekFirst();
                drumChannel.start((request.print ? "Print " : "Read ") + request.job.name,
                        () -> completeRequest(request));
            } else if (!load.isEmpty() && (load.peekFirst().tableFrame >= 0
                    || (resident + 1) * (VIRTUAL_PAGES + 1) <= RAM_FRAMES)) {
                Job job = load.peekFirst();
                drumChannel.start("Load page " + job.loaded + " for " + job.name, () -> loadPage(job));
            } else if (!input.isEmpty()) {
                Card card = input.peekFirst();
                if (card.kind != Kind.START
                        || drum.used + 1 + card.job.programCount + card.job.dataCount <= DRUM_INPUT_CAPACITY) {
                    drumChannel.start("Spool " + card.kind + " " + card.job.name, () -> spoolInput(card));
                }
            }
        }

        private void spoolInput(Card card) {
            input.removeFirst();
            Job job = card.job;
            switch (card.kind) {
                case START:
                    int size = 1 + job.programCount + job.dataCount;
                    for (int i = 0; i < size; i++) job.tracks.add(drum.takeRandom(job));
                    break;
                case PROGRAM:
                    drum.writeCard(job.tracks.get(1 + card.index), card.text, true);
                    break;
                case DATA:
                    drum.writeCard(job.tracks.get(1 + job.programCount + card.index), card.text, false);
                    break;
                case END:
                    job.place = Place.LOAD;
                    load.addLast(job);
                    event = "Job " + job.name + " entered the load queue";
                    break;
                case REJECT:
                    end(job, Result.DECK);
                    break;
                case DATA_MARK:
                    break;
            }
        }

        private void loadPage(Job job) {
            if (job.tableFrame < 0) {
                job.tableFrame = ram.takeRandom(job);
                resident++;
            }
            int frame = map(job, job.loaded);
            ram.copyFrom(drum, job.tracks.get(1 + job.loaded), frame);
            job.loaded++;
            if (job.loaded == job.programCount) {
                load.removeFirst();
                makeReady(job);
                event = "Job " + job.name + " is ready";
            }
        }

        private int map(Job job, int page) {
            int frame = ram.takeRandom(job);
            job.pages[page] = frame;
            ram.words[job.tableFrame][page] = String.format(java.util.Locale.ROOT, "%04d", frame * FRAME_SIZE);
            return frame;
        }

        private void makeReady(Job job) {
            job.place = Place.READY;
            ready.addLast(job);
        }

        private void completeRequest(Request request) {
            io.removeFirst();
            Job job = request.job;
            if (request.print) {
                outputTrack = drum.takeRandom(job);
                drum.copyFrom(ram, request.frame, outputTrack);
                if (request.timedOut) {
                    end(job, Result.TIME);
                    return;
                }
            } else {
                int source = job.tracks.get(1 + job.programCount + job.dataRead++);
                ram.copyFrom(drum, source, request.frame);
            }
            makeReady(job);
            event = "Job " + job.name + " returned from I/O";
        }

        private void execute(Job job) {
            job.si = job.pi = job.ti = 0;
            job.ir = EMPTY;
            boolean timedOut = job.ttc >= job.ttl;
            if (timedOut) job.ti = 2;
            if (job.ic >= VIRTUAL_PAGES * FRAME_SIZE || job.pages[job.ic / FRAME_SIZE] < 0) {
                job.pi = 3;
                end(job, timedOut ? Result.TIME : Result.PAGE);
                return;
            }
            job.ir = ram.words[job.pages[job.ic / FRAME_SIZE]][job.ic % FRAME_SIZE];
            if (job.ir.charAt(0) == 'H') {
                job.ic++;
                job.si = 3;
                if (!timedOut) job.ttc++;
                end(job, Result.OK);
                return;
            }
            String opcode = job.ir.substring(0, 2);
            job.ic++;
            switch (opcode) {
                case "GD": job.si = 1; break;
                case "PD": job.si = 2; break;
                case "LR": case "SR": case "CR": case "BT": break;
                default:
                    job.pi = 1;
                    end(job, timedOut ? Result.TIME : Result.OPCODE);
                    return;
            }
            if (!digits(job.ir.substring(2))) {
                job.pi = 2;
                end(job, timedOut ? Result.TIME : Result.OPERAND);
                return;
            }
            if (timedOut && job.si != 2) {
                end(job, Result.TIME);
                return;
            }

            int address = Integer.parseInt(job.ir.substring(2));
            int page = address / FRAME_SIZE;
            int offset = address % FRAME_SIZE;
            int frame = job.pages[page];
            if (job.si == 1 && job.dataRead >= job.dataCount) {
                end(job, Result.DATA);
                return;
            }
            if (frame < 0 && !opcode.equals("BT")) {
                job.pi = 3;
                if (opcode.equals("GD") || opcode.equals("SR")) {
                    map(job, page);
                    job.ic--;
                    job.ttc++;
                    event = "Job " + job.name + " mapped page " + page + " and will retry " + job.ir;
                } else {
                    end(job, timedOut ? Result.TIME : Result.PAGE);
                }
                return;
            }

            if (!timedOut) job.ttc++;
            event = "Job " + job.name + " ran " + job.ir;
            switch (opcode) {
                case "LR": job.register = ram.words[frame][offset]; break;
                case "SR": ram.words[frame][offset] = job.register; break;
                case "CR": job.flag = job.register.equals(ram.words[frame][offset]); break;
                case "BT":
                    if (job.flag) job.ic = address;
                    break;
                case "PD":
                    if (job.llc >= job.tll) {
                        end(job, timedOut ? Result.TIME : Result.LINE);
                        break;
                    }
                    job.llc++;
                    enqueueIo(job, frame, true, timedOut);
                    break;
                case "GD":
                    enqueueIo(job, frame, false, false);
                    break;
                default: throw new IllegalStateException(opcode);
            }
        }

        private void enqueueIo(Job job, int frame, boolean print, boolean timedOut) {
            job.place = Place.IO;
            io.addLast(new Request(job, frame, print, timedOut));
            cpu = null;
            event = "Job " + job.name + " queued " + job.ir;
        }

        private void end(Job job, Result result) {
            if (cpu == job) cpu = null;
            job.result = result;
            job.place = Place.TERMINATE;
            terminate.addLast(job);
            event = "Job " + job.name + "  " + result.text;
            if (logState) trace += snapshot(job);
            if (job.tableFrame >= 0) {
                ram.release(job.tableFrame);
                job.tableFrame = -1;
                for (int i = 0; i < job.pages.length; i++) {
                    if (job.pages[i] >= 0) {
                        ram.release(job.pages[i]);
                        job.pages[i] = -1;
                    }
                }
                resident--;
            }
            for (int track : job.tracks) drum.release(track);
            job.tracks.clear();
        }

        private void spoolResult(Job job) {
            if (!job.printLines.isEmpty()) {
                output.addLast(new PrintRecord(job, job.printLines.removeFirst() + "\n", false));
                return;
            }
            terminate.removeFirst();
            job.place = Place.PRINTER;
            String result = job.result == Result.DECK ? job.name + "  " + job.issue : job.result.text;
            output.addLast(new PrintRecord(job, "\n" + result + "\n\n", true));
        }

        private String snapshot(Job job) {
            StringBuilder log = new StringBuilder(7000);
            log.append("Tick ").append(time).append("  JobID: ").append(job.name)
                    .append("  ").append(job.result.text).append('\n')
                    .append("TTL: ").append(job.ttl).append("  TLL: ").append(job.tll)
                    .append("  TTC: ").append(job.ttc).append("  LLC: ").append(job.llc).append('\n')
                    .append("SI: ").append(job.si).append("  PI: ").append(job.pi).append("  TI: ").append(job.ti)
                    .append("  IC: ").append(job.ic).append("  IR: ").append(job.ir).append("  R: ")
                    .append(job.register).append("  Toggle: ").append(job.flag).append('\n')
                    .append("Page table frame: ").append(job.tableFrame).append("  Drum tracks: ").append(job.tracks)
                    .append("  Pages: ").append(Arrays.toString(job.pages)).append('\n');
            dump(log, "Drum", drum);
            dump(log, "Main memory", ram);
            return log.append('\n').toString();
        }

        private static void dump(StringBuilder log, String title, Storage storage) {
            log.append(title).append('\n');
            for (int frame = 0; frame < storage.words.length; frame++) {
                for (int word = 0; word < FRAME_SIZE; word++) {
                    log.append(frame * FRAME_SIZE + word).append(':').append(storage.words[frame][word]).append('\n');
                }
            }
        }
    }

    private static boolean digits(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        }
        return true;
    }

    private static final class Player extends JFrame {
        private static final Color BACKGROUND = new Color(0xEDF2F8);
        private static final Color INK = new Color(0x192D43);
        private static final Color MUTED = new Color(0x50637B);
        private static final Color TRACK = new Color(0xDCE6F0);
        private static final Color[] PALETTE = {
            new Color(0x155DA0), new Color(0x146D56), new Color(0x6844A3),
            new Color(0x8F4A20), new Color(0x90385A)
        };
        private static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 13);
        private static final int[] SPEEDS = {450, 180, 65};

        private final JLabel source = new JLabel();
        private final JLabel status = new JLabel();
        private final CpuPanel cpu = new CpuPanel("IC:Next instruction address", "IR:Instruction register",
                "R:General purpose register", "C:Compare flag", "SI:Service interrupt", "PI:Program interrupt",
                "TI:Time interrupt", "PTR:Page table frame", "Job:Current job");
        private final JTextArea inputCard = display(2);
        private final JTextArea printout = display(7);
        private final JButton play = new JButton("Play");
        private final JButton step = new JButton("Step");
        private final ScheduleView view = new ScheduleView();
        private final StorageModel ramModel = new StorageModel(false);
        private final StorageModel drumModel = new StorageModel(true);
        private final Timer timer = new Timer(16, event -> animate());
        private Path path;
        private List<String> lines;
        private Machine machine;
        private boolean playing;
        private int speed = SPEEDS[1];
        private int duration;
        private long transitionStart;
        private long nextTick;

        Player(Path path, List<String> lines) {
            super("Phase 3 | Job Scheduler");
            this.path = path;
            this.lines = lines;
            machine = new Machine(lines, false);
            setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            JPanel root = new JPanel(new BorderLayout(0, 10));
            root.setBackground(BACKGROUND);
            root.setBorder(new EmptyBorder(14, 18, 14, 18));
            setContentPane(root);

            JPanel heading = new JPanel(new GridLayout(2, 1, 0, 2));
            heading.setOpaque(false);
            JLabel title = new JLabel("Phase 3 Scheduler");
            title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 25));
            title.setForeground(INK);
            heading.add(title);
            heading.add(source);

            JPanel header = new JPanel(new BorderLayout());
            header.setOpaque(false);
            header.add(heading, BorderLayout.WEST);
            header.add(controls(), BorderLayout.EAST);
            root.add(header, BorderLayout.NORTH);
            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("Scheduler", view);
            tabs.addTab("Full memory", storageInspector(ramModel));
            tabs.addTab("Full drum", storageInspector(drumModel));
            root.add(cpu.dock(), BorderLayout.WEST);
            root.add(tabs, BorderLayout.CENTER);

            JPanel footer = new JPanel(new BorderLayout(0, 6));
            footer.setOpaque(false);
            JPanel output = new JPanel(new GridLayout(1, 2, 10, 0));
            output.setOpaque(false);
            output.add(displayPanel("Last input card", inputCard));
            output.add(displayPanel("Printer output", printout));
            footer.add(output, BorderLayout.CENTER);
            status.setFont(status.getFont().deriveFont(Font.BOLD));
            footer.add(status, BorderLayout.SOUTH);
            root.add(footer, BorderLayout.SOUTH);
            refresh();
            pack();
            setMinimumSize(getSize());
            setLocationByPlatform(true);
        }

        private JPanel controls() {
            JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 8));
            controls.setOpaque(false);
            JButton open = new JButton("Open deck…");
            open.addActionListener(event -> openDeck());
            JButton reset = new JButton("Reset");
            reset.addActionListener(event -> reset(path, lines));
            step.addActionListener(event -> {
                pause();
                advance(System.nanoTime());
            });
            play.addActionListener(event -> {
                if (playing) {
                    pause();
                } else {
                    playing = true;
                    play.setText("Pause");
                    nextTick = System.nanoTime();
                    timer.start();
                }
            });
            JComboBox<String> speeds = new JComboBox<>(new String[]{"Slow", "Normal", "Fast"});
            speeds.setSelectedIndex(1);
            speeds.addActionListener(event -> {
                speed = SPEEDS[speeds.getSelectedIndex()];
                nextTick = System.nanoTime() + speed * 1_000_000L;
            });
            controls.add(open);
            controls.add(reset);
            controls.add(step);
            controls.add(play);
            controls.add(new JLabel("Speed"));
            controls.add(speeds);
            return controls;
        }

        private void openDeck() {
            pause();
            JFileChooser chooser = new JFileChooser(path.toAbsolutePath().getParent().toFile());
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                Path selection = chooser.getSelectedFile().toPath();
                try {
                    reset(selection, Files.readAllLines(selection));
                } catch (IOException failure) {
                    JOptionPane.showMessageDialog(this, failure.getMessage(), "Cannot open deck",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        }

        private void reset(Path path, List<String> lines) {
            pause();
            timer.stop();
            duration = 0;
            this.path = path;
            this.lines = lines;
            machine = new Machine(lines, false);
            view.previous.clear();
            view.current.clear();
            Arrays.fill(view.sizes, 0);
            printout.setText("");
            refresh();
            view.repaint();
        }

        private void pause() {
            playing = false;
            play.setText("Play");
        }

        private void animate() {
            long now = System.nanoTime();
            if (playing && now >= nextTick) advance(now);
            view.repaint();
            if (!playing && progress(now) >= 1) timer.stop();
        }

        private double progress(long now) {
            if (duration == 0) return 1;
            double elapsed = Math.max(0, Math.min(1, (now - transitionStart) / (duration * 1_000_000.0)));
            return elapsed * elapsed * (3 - 2 * elapsed);
        }

        private void advance(long now) {
            if (machine.finished) return;
            double amount = progress(now);
            machine.tick();
            view.update(amount);
            transitionStart = now;
            duration = Math.min(350, playing ? speed - 8 : Math.max(speed, 220));
            nextTick = now + speed * 1_000_000L;
            if (!machine.emitted.isEmpty()) {
                printout.append(machine.emitted);
                printout.setCaretPosition(printout.getDocument().getLength());
            }
            if (machine.finished) pause();
            refresh();
            timer.start();
        }

        private void refresh() {
            source.setText(path.getFileName() + "    Tick " + machine.time + "    Cards " + machine.cursor
                    + " / " + machine.deck.cards.size());
            Job current = machine.cpu;
            if (current == null) {
                cpu.update("Idle", "·", "·", "·", "·", "·", "·", "·", "·", "·");
            } else {
                cpu.update("Time " + current.ttc + "/" + current.ttl + "  Lines " + current.llc + "/" + current.tll,
                        Integer.toString(current.ic), current.ir, current.register, Boolean.toString(current.flag),
                        Integer.toString(current.si), Integer.toString(current.pi), Integer.toString(current.ti),
                        Integer.toString(current.tableFrame), current.name);
            }
            if (!inputCard.getText().equals(machine.lastCard)) inputCard.setText(machine.lastCard);
            status.setText(machine.event);
            status.setToolTipText(machine.event);
            play.setEnabled(!machine.finished);
            ramModel.fireTableDataChanged();
            drumModel.fireTableDataChanged();
            step.setEnabled(!machine.finished);
        }

        private static JTextArea display(int rows) {
            JTextArea text = new JTextArea(rows, 28);
            text.setEditable(false);
            text.setFont(MONO);
            text.setForeground(INK);
            text.setBorder(new EmptyBorder(5, 7, 5, 7));
            return text;
        }

        private static JPanel displayPanel(String label, JTextArea text) {
            JPanel panel = new JPanel(new BorderLayout(0, 3));
            panel.setOpaque(false);
            panel.add(new JLabel(label), BorderLayout.NORTH);
            panel.add(new JScrollPane(text), BorderLayout.CENTER);
            return panel;
        }

        private static JScrollPane storageInspector(StorageModel model) {
            JTable table = new JTable(model);
            table.setFont(MONO);
            table.setRowHeight(24);
            table.setFillsViewportHeight(true);
            table.getTableHeader().setReorderingAllowed(false);
            table.getColumnModel().getColumn(0).setPreferredWidth(70);
            table.getColumnModel().getColumn(1).setPreferredWidth(200);
            table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
                @Override
                public Component getTableCellRendererComponent(JTable grid, Object value,
                        boolean selected, boolean focus, int row, int column) {
                    super.getTableCellRendererComponent(grid, value, selected, focus, row, column);
                    setHorizontalAlignment(column < 2 ? SwingConstants.LEFT : SwingConstants.CENTER);
                    if (!selected) {
                        Storage storage = model.storage();
                        Job owner = storage.owners[row];
                        Color background = row % 2 == 0 ? Color.WHITE : BACKGROUND;
                        if (column == 1 && owner != null) {
                            background = new Color(0xDCEBFB);
                        }
                        setBackground(background);
                        setForeground(EMPTY.equals(value) ? MUTED : INK);
                    }
                    return this;
                }
            });
            return new JScrollPane(table);
        }

        private final class StorageModel extends AbstractTableModel {
            private final boolean drum;

            StorageModel(boolean drum) {
                this.drum = drum;
            }

            Storage storage() {
                return drum ? machine.drum : machine.ram;
            }

            @Override
            public int getRowCount() {
                return drum ? DRUM_TRACKS : RAM_FRAMES;
            }

            @Override
            public int getColumnCount() {
                return FRAME_SIZE + 2;
            }

            @Override
            public String getColumnName(int column) {
                if (column == 0) return "Base";
                if (column == 1) return "Storage use";
                return "+" + (column - 2);
            }

            @Override
            public Object getValueAt(int row, int column) {
                Storage storage = storage();
                if (column == 0) {
                    return String.format(java.util.Locale.ROOT, "%03d", row * FRAME_SIZE);
                }
                if (column >= 2) return storage.words[row][column - 2];

                Job job = storage.owners[row];
                if (job == null) {
                    return "Free";
                }
                return job.name + "  " + (drum ? drumUse(job, row) : ramUse(job, row));
            }

            private String ramUse(Job job, int row) {
                if (row == job.tableFrame) return "Page table";
                for (int page = 0; page < job.pages.length; page++) {
                    if (job.pages[page] == row) return "Virtual page " + page;
                }
                return "RAM";
            }

            private String drumUse(Job job, int row) {
                if (row == machine.outputTrack) return "Output";
                int index = job.tracks.indexOf(row);
                if (index == 0) return "Directory";
                if (index <= job.programCount) return "Program page " + (index - 1);
                return "Data card " + (index - job.programCount);
            }
        }

        private static final class CpuPanel extends JPanel {
            private static final Color CHIP = new Color(0x182A40);
            private static final Color CELL = new Color(0x243C57);
            private static final Color LABEL = new Color(0xAFC6DC);
            private static final Color SIGNAL = new Color(0x8EE2BD);
            private final JLabel[] values;
            private final JLabel summary = new JLabel(" ");

            CpuPanel(String... registers) {
                super(new BorderLayout(0, 8));
                setPreferredSize(new Dimension(234, 234));
                setBackground(CHIP);
                setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(0x536E89), 2),
                        new EmptyBorder(10, 10, 10, 10)));

                JLabel title = new JLabel("CPU");
                title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
                title.setForeground(Color.WHITE);
                add(title, BorderLayout.NORTH);

                JPanel matrix = new JPanel(new GridLayout(3, registers.length / 3, 5, 5));
                matrix.setOpaque(false);
                values = new JLabel[registers.length];
                for (int i = 0; i < registers.length; i++) {
                    String[] register = registers[i].split(":", 2);
                    JLabel label = new JLabel(register[0]);
                    label.setFont(label.getFont().deriveFont(Font.BOLD, 11f));
                    label.setForeground(LABEL);

                    JLabel value = new JLabel("·");
                    value.setFont(MONO.deriveFont(Font.BOLD, 15f));
                    value.setForeground(SIGNAL);

                    JPanel tile = new JPanel(new BorderLayout());
                    tile.setBackground(CELL);
                    tile.setBorder(new EmptyBorder(3, 6, 2, 4));
                    tile.setToolTipText(register[1]);
                    label.setToolTipText(register[1]);
                    value.setToolTipText(register[1]);
                    tile.add(label, BorderLayout.NORTH);
                    tile.add(value, BorderLayout.CENTER);
                    matrix.add(tile);
                    values[i] = value;
                }
                add(matrix, BorderLayout.CENTER);
                summary.setForeground(LABEL);
                summary.setFont(MONO.deriveFont(11f));
                add(summary, BorderLayout.SOUTH);
            }

            JPanel dock() {
                JPanel dock = new JPanel(new BorderLayout());
                dock.setOpaque(false);
                dock.setBorder(new EmptyBorder(0, 0, 0, 12));
                dock.add(this, BorderLayout.NORTH);
                return dock;
            }

            void update(String detail, String... state) {
                summary.setText(detail);
                for (int i = 0; i < state.length; i++) {
                    values[i].setText(state[i]);
                }
            }
        }


        private final class ScheduleView extends JComponent {
            private static final int LABEL = 146;
            private static final int TOP = 104;
            private static final int PITCH = 92;
            private static final int SLOTS = 8;

            private final Map<Job, Position> previous = new LinkedHashMap<>();
            private final Map<Job, Position> current = new LinkedHashMap<>();
            private final int[] sizes = new int[7];

            ScheduleView() {
                setPreferredSize(new Dimension(1000, 424));
            }

            void update(double amount) {
                Map<Job, Position> next = new LinkedHashMap<>();
                Arrays.fill(sizes, 0);
                for (Job job : machine.jobs.values()) {
                    if (job.place == Place.READER) add(next, job, 0);
                }
                machine.load.forEach(job -> add(next, job, 1));
                machine.ready.forEach(job -> add(next, job, 2));
                if (machine.cpu != null) add(next, machine.cpu, 3);
                machine.io.forEach(request -> add(next, request.job, 4));
                machine.terminate.forEach(job -> add(next, job, 5));
                if (machine.printing != null && machine.printing.last) add(next, machine.printing.job, 6);
                for (PrintRecord record : machine.output) {
                    if (record.last) add(next, record.job, 6);
                }

                Map<Job, Position> from = new LinkedHashMap<>();
                next.forEach((job, position) -> {
                    Position origin = current.get(job);
                    from.put(job, origin == null ? new Position(-1, position.lane)
                            : previous.getOrDefault(job, origin).toward(origin, amount));
                });
                current.clear();
                current.putAll(next);
                previous.clear();
                previous.putAll(from);
            }

            private void add(Map<Job, Position> positions, Job job, int lane) {
                int index = sizes[lane]++;
                if (index < SLOTS) positions.put(job, new Position(index, lane));
            }

            @Override
            protected void paintComponent(Graphics context) {
                super.paintComponent(context);
                Graphics2D g = (Graphics2D) context.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    double amount = progress(System.nanoTime());
                    int width = (getWidth() - 24) / 3;
                    channel(g, 0, width, "Channel 1   Card reader", machine.reader, amount);
                    channel(g, width + 12, width, "Channel 2   Printer", machine.printer, amount);
                    channel(g, 2 * (width + 12), width, "Channel 3   Drum", machine.drumChannel, amount);

                    g.setFont(MONO);
                    g.setColor(MUTED);
                    g.drawString("RAM " + machine.ram.used + "/30 frames    Drum " + machine.drum.used
                            + "/50 tracks    Buffers " + machine.buffersUsed() + "/10    CPU slice "
                            + (machine.cpu == null ? 0 : machine.slice) + "/9", 8, 88);
                    int height = Math.max(38, (getHeight() - TOP) / sizes.length);
                    String[] labels = {"Input spooling", "Load queue", "Ready queue", "CPU",
                        "I/O queue", "Terminate queue", "Printer queue"};
                    for (int lane = 0; lane < labels.length; lane++) {
                        int y = TOP + lane * height;
                        g.setColor(Color.WHITE);
                        g.fillRoundRect(0, y, getWidth(), height - 5, 10, 10);
                        g.setColor(INK);
                        g.setFont(MONO.deriveFont(Font.BOLD));
                        g.drawString(labels[lane], 10, y + 24);
                        if (sizes[lane] > SLOTS) {
                            g.setColor(MUTED);
                            g.drawString("+" + (sizes[lane] - SLOTS), LABEL + SLOTS * PITCH, y + 24);
                        }
                    }

                    g.clipRect(LABEL, TOP, getWidth() - LABEL, height * sizes.length);
                    current.forEach((job, target) -> {
                        Position position = previous.get(job).toward(target, amount);
                        int x = LABEL + (int) Math.round(position.slot * PITCH);
                        int y = TOP + (int) Math.round(position.lane * height) + 5;
                        g.setColor(PALETTE[(job.serial - 1) % PALETTE.length]);
                        g.fillRoundRect(x, y, 84, height - 15, 10, 10);
                        g.setFont(MONO.deriveFont(Font.BOLD));
                        g.setColor(Color.WHITE);
                        String label = job.name;
                        if (label.length() > 10) label = label.substring(0, 9) + "…";
                        g.drawString(label, x + 8, y + 18);
                    });
                } finally {
                    g.dispose();
                }
            }

            private void channel(Graphics2D g, int x, int width, String label, Channel channel, double amount) {
                g.setColor(Color.WHITE);
                g.fillRoundRect(x, 0, width, 65, 12, 12);
                g.setFont(MONO.deriveFont(Font.BOLD));
                g.setColor(INK);
                g.drawString(label, x + 10, 19);
                g.setFont(MONO);
                g.setColor(MUTED);
                g.drawString(channel.label, x + 10, 39);
                g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(TRACK);
                g.drawLine(x + 12, 53, x + width - 12, 53);
                if (!channel.idle()) {
                    double completed = (channel.duration - channel.remaining + amount) / channel.duration;
                    g.setColor(PALETTE[0]);
                    g.drawLine(x + 12, 53, x + 12 + (int) ((width - 24) * completed), 53);
                }
            }
        }

        private static final class Position {
            final double slot, lane;

            Position(double slot, double lane) {
                this.slot = slot;
                this.lane = lane;
            }

            Position toward(Position target, double progress) {
                return new Position(slot + (target.slot - slot) * progress,
                        lane + (target.lane - lane) * progress);
            }
        }
    }
}
