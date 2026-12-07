import java.awt.*;
import java.awt.geom.Line2D;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

public class Phase_2 {
    private static final int PAGE_SIZE = 10;
    private static final int PAGES = 10;
    private static final int FRAMES = 30;
    private static final int CARD_SIZE = 40;
    private static final String EMPTY = "@@@@";

    public static void main(String[] args) throws IOException {
        boolean animate = args.length > 0 && args[0].equals("--animate");
        if (args.length > 2 || (args.length > 0 && args[0].startsWith("--") && !animate)) {
            System.err.println("Usage: java Phase_2.java [input [output] | --animate [input]]");
            return;
        }
        Path input = Path.of(animate
                ? (args.length == 2 ? args[1] : "input.txt")
                : (args.length > 0 ? args[0] : "input.txt"));
        Machine machine = new Machine(Files.readAllLines(input), new Random().nextLong());
        if (animate) {
            SwingUtilities.invokeLater(() -> new Player(input, machine).setVisible(true));
            return;
        }
        Path output = Path.of(args.length == 2 ? args[1] : "out.txt");
        if (input.toAbsolutePath().normalize().equals(output.toAbsolutePath().normalize())
                || (Files.exists(output) && Files.isSameFile(input, output))) {
            throw new IOException("Input and output must be different files.");
        }
        try (BufferedWriter writer = args.length == 2
                ? Files.newBufferedWriter(output)
                : Files.newBufferedWriter(output, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            while (!machine.finished) {
                machine.step();
                writer.write(machine.emitted);
            }
        }
    }

    private enum Mode { BETWEEN, LOADING, RUNNING, DRAINING }
    private enum Access { NONE, FETCH, READ, WRITE, FAULT }

    private enum Result {
        OK("Terminated Sucessfully"),
        DATA("Out of Data"),
        LINE("Line limit exceeded"),
        TIME("Time Limit Exceeded"),
        OPCODE("OP code error"),
        OPERAND("Operand error"),
        PAGE("Invalid page fault");

        final String message;

        Result(String message) {
            this.message = message;
        }
    }

    private static final class Machine {
        final List<String> deck;
        final long seed;
        final Random random;
        final String[] memory = new String[FRAMES * PAGE_SIZE];
        final int[] pages = new int[PAGES];
        final boolean[] used = new boolean[FRAMES];
        Mode mode = Mode.BETWEEN;
        boolean finished;
        boolean flag;
        int cursor, ic, si, pi, ti, ttc, llc, ttl, tll, loadPage;
        int ptr = -1;
        int job = -1;
        int fetch = -1;
        int va = -1;
        int pa = -1;
        int count;
        int retry = -1;
        Access access = Access.NONE;
        String ir = EMPTY;
        String register = EMPTY;
        String card = "";
        String event = "Ready to read the deck";
        String emitted = "";

        Machine(List<String> deck, long seed) {
            this.deck = deck;
            this.seed = seed;
            random = new Random(seed);
            Arrays.fill(memory, EMPTY);
            Arrays.fill(pages, -1);
        }

        void step() {
            emitted = "";
            access = Access.NONE;
            fetch = va = pa = -1;
            count = 0;
            si = pi = ti = 0;
            if (mode == Mode.RUNNING) {
                if (retry >= 0) {
                    int address = retry;
                    retry = -1;
                    if (budgetSpent()) {
                        terminate(Result.TIME);
                    } else {
                        if (ir.startsWith("GD")) {
                            si = 1;
                        }
                        transfer(ir.substring(0, 2), address);
                    }
                } else {
                    execute();
                }
                return;
            }

            if (cursor == deck.size()) {
                if (mode != Mode.BETWEEN) {
                    deckError("Missing $END");
                } else {
                    event = "Deck complete";
                }
                finished = true;
                return;
            }

            card = deck.get(cursor++);
            if (card.startsWith("$AMJ")) {
                if (mode != Mode.BETWEEN) {
                    deckError("Missing $END before the next job");
                }
                startJob();
            } else if (card.startsWith("$END")) {
                if (mode == Mode.LOADING) {
                    deckError("Missing $DTA");
                } else if (mode == Mode.DRAINING) {
                    event = "Finished reading job " + job;
                } else {
                    deckError("Unexpected $END");
                }
                mode = Mode.BETWEEN;
            } else if (mode == Mode.LOADING && card.startsWith("$DTA")) {
                mode = Mode.RUNNING;
                event = "CPU starts at virtual address 00";
            } else if (mode == Mode.LOADING && !card.startsWith("$")) {
                loadProgram();
            } else if (mode == Mode.DRAINING) {
                event = "Skipped unused data card";
            } else if (mode != Mode.BETWEEN || !card.isBlank()) {
                deckError("Expected " + (mode == Mode.BETWEEN ? "$AMJ" : "program card or $DTA"));
                mode = Mode.DRAINING;
            } else {
                event = "Skipped blank card";
            }
        }

        private void startJob() {
            ptr = job = -1;
            ic = ttc = llc = loadPage = ttl = tll = 0;
            ir = register = EMPTY;
            flag = false;
            Arrays.fill(memory, EMPTY);
            Arrays.fill(pages, -1);
            Arrays.fill(used, false);
            if (card.length() < 16 || !digits(card.substring(4, 16))) {
                deckError("Invalid $AMJ header");
                mode = Mode.DRAINING;
                return;
            }
            job = Integer.parseInt(card.substring(4, 8));
            ttl = Integer.parseInt(card.substring(8, 12));
            tll = Integer.parseInt(card.substring(12, 16));
            ptr = allocateFrame();
            mode = Mode.LOADING;
            event = "Job " + job + " allocated page table frame " + ptr;
        }

        private int allocateFrame() {
            int free = 0;
            for (boolean allocated : used) {
                if (!allocated) free++;
            }
            int choice = random.nextInt(free);
            for (int frame = 0; frame < FRAMES; frame++) {
                if (!used[frame] && choice-- == 0) {
                    used[frame] = true;
                    return frame;
                }
            }
            throw new IllegalStateException("No free frame");
        }

        private int map(int address) {
            int page = address / PAGE_SIZE;
            int frame = allocateFrame();
            pages[page] = frame;
            memory[ptr * PAGE_SIZE + page] = String.format(Locale.ROOT, "%04d", frame * PAGE_SIZE);
            return frame * PAGE_SIZE;
        }

        private void loadProgram() {
            if (loadPage == PAGES) {
                deckError("Program exceeds ten pages");
                mode = Mode.DRAINING;
                return;
            }
            int address = loadPage++ * PAGE_SIZE;
            int start = map(address);
            int end = cardEnd(card);
            int words = 0;
            for (int offset = 0; offset < end && words < PAGE_SIZE;) {
                int width = card.charAt(offset) == 'H' ? 1 : 4;
                int next = Math.min(offset + width, end);
                String word = card.substring(offset, next);
                memory[start + words++] = word + EMPTY.substring(word.length());
                offset = next;
            }
            mark(address, start, PAGE_SIZE, Access.WRITE);
            event = "Loaded program page " + address / PAGE_SIZE + " into frame " + start / PAGE_SIZE;
        }

        private void execute() {
            ir = EMPTY;
            boolean timedOut = budgetSpent();
            if (ic >= PAGES * PAGE_SIZE) {
                pi = 2;
                terminate(Result.OPERAND);
                return;
            }

            int address = ic;
            int location = physical(address);
            if (location < 0) {
                mark(address, -1, 0, Access.FAULT);
                pi = 3;
                terminate(Result.PAGE);
                return;
            }
            fetch = location;
            mark(address, location, 1, Access.FETCH);
            ir = memory[location];
            ic++;
            if (ir.charAt(0) == 'H') {
                si = 3;
                terminate(Result.OK);
                return;
            }

            String opcode = ir.substring(0, 2);
            switch (opcode) {
                case "GD": si = 1; break;
                case "PD": si = 2; break;
                case "LR": case "SR": case "CR": case "BT": break;
                default:
                    pi = 1;
                    terminate(Result.OPCODE);
                    return;
            }
            if (!digits(ir.substring(2))) {
                pi = 2;
                terminate(Result.OPERAND);
                return;
            }
            int operand = Integer.parseInt(ir.substring(2));
            if (si != 0) {
                operand -= operand % PAGE_SIZE;
            }
            if (timedOut && si != 2) {
                terminate(Result.TIME);
                return;
            }
            transfer(opcode, operand);
        }

        private void transfer(String opcode, int operand) {
            if (opcode.equals("GD") && noData()) {
                terminate(Result.DATA);
                return;
            }

            int physical = physical(operand);
            if (opcode.equals("PD") && ++llc > tll) {
                terminate(Result.LINE);
                return;
            }
            if (physical < 0) {
                pi = 3;
                mark(operand, -1, 0, Access.FAULT);
                if (ti != 0) {
                    terminate(Result.TIME);
                } else if (opcode.equals("GD") || opcode.equals("SR")) {
                    int frameBase = map(operand);
                    ttc++;
                    retry = operand;
                    mark(operand, frameBase, PAGE_SIZE, Access.FAULT);
                    event = "PI 3   Page " + operand / PAGE_SIZE + " allocated frame " + frameBase / PAGE_SIZE;
                } else {
                    terminate(Result.PAGE);
                }
                return;
            }

            switch (opcode) {
                case "GD":
                    card = deck.get(cursor++);
                    storeCard(physical);
                    mark(operand, physical, PAGE_SIZE, Access.WRITE);
                    event = ir + "   Read data card";
                    break;
                case "PD":
                    StringBuilder line = new StringBuilder(CARD_SIZE + 1);
                    for (int i = physical; i < physical + PAGE_SIZE; i++) {
                        for (int j = 0; j < 4; j++) {
                            char value = memory[i].charAt(j);
                            if (value != '@') line.append(value);
                        }
                    }
                    emitted = line.append('\n').toString();
                    mark(operand, physical, PAGE_SIZE, Access.READ);
                    event = ir + "   Print page";
                    break;
                case "LR":
                    register = memory[physical];
                    mark(operand, physical, 1, Access.READ);
                    event = ir + "   Load register";
                    break;
                case "SR":
                    memory[physical] = register;
                    mark(operand, physical, 1, Access.WRITE);
                    event = ir + "   Store register";
                    break;
                case "CR":
                    flag = register.equals(memory[physical]);
                    mark(operand, physical, 1, Access.READ);
                    event = ir + "   Compare flag is " + flag;
                    break;
                case "BT":
                    if (flag) ic = operand;
                    mark(operand, physical, 1, Access.NONE);
                    event = ir + (flag ? "   Branch taken" : "   Branch skipped");
                    break;
                default:
                    throw new IllegalStateException("Unknown opcode " + opcode);
            }
            if (ti != 0) {
                terminate(Result.TIME);
            } else {
                ttc++;
            }
        }

        private int physical(int address) {
            int frame = pages[address / PAGE_SIZE];
            return frame < 0 ? -1 : frame * PAGE_SIZE + address % PAGE_SIZE;
        }

        private boolean budgetSpent() {
            if (ttc < ttl) return false;
            ti = 2;
            return true;
        }

        private boolean noData() {
            return cursor == deck.size() || deck.get(cursor).startsWith("$END")
                    || deck.get(cursor).startsWith("$AMJ");
        }

        private void storeCard(int start) {
            int end = cardEnd(card);
            for (int offset = 0; offset < end; offset += 4) {
                String word = card.substring(offset, Math.min(offset + 4, end));
                int address = start + offset / 4;
                memory[address] = word + memory[address].substring(word.length());
            }
        }

        private void mark(int virtual, int physical, int length, Access kind) {
            va = virtual;
            pa = physical;
            count = length;
            access = kind;
        }

        private void terminate(Result result) {
            event = result == Result.OK ? "Job " + job + " halted" : result.message;
            emitted += "\n\nJobID: " + job + "\tTTL: " + ttl + "\tTLL: " + tll
                    + "\nTTC: " + ttc + "\tLLC: " + llc
                    + "\n\nSI: " + si + "\tPI: " + pi + "\tTI: " + ti
                    + "\n\nIC: " + ic + "\nIR: " + ir + "\nR: " + register
                    + "\nToggle: " + flag + "\n\n" + result.message + "\n\n";
            mode = Mode.DRAINING;
        }

        private void deckError(String reason) {
            event = "Card " + cursor + ": " + reason;
            emitted += "\n" + event + "\n";
        }

        private static int cardEnd(String card) {
            int padding = card.indexOf('@');
            return Math.min(CARD_SIZE, padding < 0 ? card.length() : padding);
        }

        private static boolean digits(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) < '0' || text.charAt(i) > '9') return false;
            }
            return true;
        }
    }

    private static final class Player extends JFrame {
        private static final Color PAPER = new Color(0xF1F5F9);
        private static final Color INK = new Color(0x172B40);
        private static final Color MUTED = new Color(0x4E637A);
        private static final Color BORDER = new Color(0xD5DFEA);
        private static final Color FETCH = new Color(0x7154B8);
        private static final Color READ = new Color(0x1769AA);
        private static final Color WRITE = new Color(0x16714B);
        private static final Color FAULT = new Color(0xA64A12);
        private static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 13);
        private static final int[] DELAYS = {1100, 650, 260};

        private final JLabel source = new JLabel();
        private final CpuPanel cpu = new CpuPanel("IC:Next instruction address", "IR:Instruction register",
                "R:General purpose register", "C:Compare flag", "SI:Service interrupt", "PI:Program interrupt",
                "TI:Time interrupt", "PTR:Page table frame", "Job:Current job");
        private final JLabel status = new JLabel();
        private final JTextArea card = textArea(2);
        private final JTextArea output = textArea(7);
        private final JButton play = new JButton("Play");
        private final JButton step = new JButton("Step");
        private final PagingView view = new PagingView();
        private final MemoryModel memoryModel = new MemoryModel();
        private final Timer timer = new Timer(16, event -> tick());

        private Path input;
        private Machine machine;
        private boolean playing;
        private int delay = DELAYS[1];
        private long next;
        private long transitionStart;
        private int transitionMillis;

        Player(Path input, Machine machine) {
            super("Phase 2 | Paging Simulator");
            this.input = input;
            this.machine = machine;
            setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

            JPanel root = new JPanel(new BorderLayout(0, 12));
            root.setBackground(PAPER);
            root.setBorder(new EmptyBorder(15, 18, 15, 18));
            setContentPane(root);

            JPanel header = new JPanel(new BorderLayout());
            header.setOpaque(false);
            JLabel title = new JLabel("Phase 2 Simulator");
            title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 25));
            title.setForeground(INK);
            JPanel heading = new JPanel(new GridLayout(2, 1));
            heading.setOpaque(false);
            heading.add(title);
            heading.add(source);
            header.add(heading, BorderLayout.WEST);
            header.add(controls(), BorderLayout.EAST);
            root.add(header, BorderLayout.NORTH);

            JPanel center = new JPanel(new BorderLayout(0, 8));
            center.setOpaque(false);
            center.add(cpu.dock(), BorderLayout.WEST);
            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("Paging", view);
            tabs.addTab("Full memory", memoryInspector());
            center.add(tabs, BorderLayout.CENTER);

            JPanel io = new JPanel(new GridLayout(1, 2, 10, 0));
            io.setOpaque(false);
            io.add(panel("Current input card", card));
            io.add(panel("Printer output and job reports", output));
            center.add(io, BorderLayout.SOUTH);
            root.add(center, BorderLayout.CENTER);
            status.setFont(status.getFont().deriveFont(Font.BOLD, 14f));
            status.setForeground(INK);
            root.add(status, BorderLayout.SOUTH);

            refresh();
            pack();
            setMinimumSize(getSize());
            setLocationByPlatform(true);
        }

        private JPanel controls() {
            JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 7, 8));
            controls.setOpaque(false);
            JButton open = new JButton("Open deck…");
            open.addActionListener(event -> openDeck());
            JButton reset = new JButton("Reset");
            reset.addActionListener(event -> reset(input, new Machine(machine.deck, machine.seed)));
            play.addActionListener(event -> {
                if (playing) {
                    pause();
                } else {
                    playing = true;
                    play.setText("Pause");
                    next = System.nanoTime();
                    timer.start();
                }
            });
            step.addActionListener(event -> {
                pause();
                advance(System.nanoTime());
            });
            JComboBox<String> speed = new JComboBox<>(new String[]{"Slow", "Normal", "Fast"});
            speed.setSelectedIndex(1);
            speed.addActionListener(event -> {
                delay = DELAYS[speed.getSelectedIndex()];
                next = System.nanoTime() + delay * 1_000_000L;
            });
            controls.add(open);
            controls.add(reset);
            controls.add(step);
            controls.add(play);
            controls.add(new JLabel("Speed"));
            controls.add(speed);
            return controls;
        }

        private void tick() {
            long now = System.nanoTime();
            if (playing && now >= next) {
                advance(now);
            }
            view.repaint();
            if (!playing && progress(now) >= 1) timer.stop();
        }

        private void advance(long now) {
            if (machine.finished) return;
            machine.step();
            transitionStart = now;
            transitionMillis = Math.min(420, delay - 40);
            next = now + delay * 1_000_000L;
            if (!machine.emitted.isEmpty()) {
                output.append(machine.emitted);
                output.setCaretPosition(output.getDocument().getLength());
            }
            if (machine.finished) pause();
            refresh();
            timer.start();
        }

        private double progress(long now) {
            if (transitionMillis == 0) return 1;
            double time = Math.min(1, Math.max(0, (now - transitionStart) / (transitionMillis * 1_000_000.0)));
            return time * time * (3 - 2 * time);
        }

        private void pause() {
            playing = false;
            play.setText("Play");
        }

        private void openDeck() {
            pause();
            JFileChooser chooser = new JFileChooser(input.toAbsolutePath().getParent().toFile());
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                Path selected = chooser.getSelectedFile().toPath();
                try {
                    reset(selected, new Machine(Files.readAllLines(selected), new Random().nextLong()));
                } catch (IOException failure) {
                    JOptionPane.showMessageDialog(this, failure.getMessage(), "Cannot open deck",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        }

        private void reset(Path path, Machine replacement) {
            pause();
            timer.stop();
            transitionMillis = 0;
            input = path;
            machine = replacement;
            output.setText("");
            refresh();
        }

        private void refresh() {
            source.setText(input.getFileName() + "    Card " + machine.cursor + " / " + machine.deck.size());
            cpu.update("Time " + machine.ttc + "/" + machine.ttl + "  Lines " + machine.llc + "/" + machine.tll,
                    number(machine.ic, 2), machine.ir, machine.register, Boolean.toString(machine.flag),
                    Integer.toString(machine.si), Integer.toString(machine.pi), Integer.toString(machine.ti),
                    number(machine.ptr, 2), number(machine.job, 4));
            if (!card.getText().equals(machine.card)) card.setText(machine.card);
            status.setText(machine.event);
            status.setToolTipText(machine.event);
            memoryModel.fireTableDataChanged();
            step.setEnabled(!machine.finished);
            play.setEnabled(!machine.finished);
            view.repaint();
        }

        private static JTextArea textArea(int rows) {
            JTextArea area = new JTextArea(rows, 30);
            area.setFont(MONO);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setBorder(new EmptyBorder(5, 8, 5, 8));
            return area;
        }

        private static JPanel panel(String title, JTextArea area) {
            JPanel panel = new JPanel(new BorderLayout(0, 4));
            panel.setOpaque(false);
            panel.add(new JLabel(title), BorderLayout.NORTH);
            panel.add(new JScrollPane(area), BorderLayout.CENTER);
            return panel;
        }

        private static Color color(Access access) {
            switch (access) {
                case FETCH: return FETCH;
                case READ: return READ;
                case WRITE: return WRITE;
                case FAULT: return FAULT;
                default: return MUTED;
            }
        }

        private static String number(int value, int width) {
            if (value < 0) return "·";
            String text = Integer.toString(value);
            return "0".repeat(Math.max(0, width - text.length())) + text;
        }

        private JScrollPane memoryInspector() {
            JTable table = new JTable(memoryModel);
            table.setFont(MONO);
            table.setRowHeight(24);
            table.setFillsViewportHeight(true);
            table.getTableHeader().setReorderingAllowed(false);
            table.getColumnModel().getColumn(0).setPreferredWidth(70);
            table.getColumnModel().getColumn(1).setPreferredWidth(135);
            table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
                @Override
                public Component getTableCellRendererComponent(JTable grid, Object value,
                        boolean selected, boolean focus, int row, int column) {
                    super.getTableCellRendererComponent(grid, value, selected, focus, row, column);
                    setHorizontalAlignment(column < 2 ? SwingConstants.LEFT : SwingConstants.CENTER);
                    if (!selected) {
                        int address = row * PAGE_SIZE + column - 2;
                        Color background = row % 2 == 0 ? Color.WHITE : PAPER;
                        if (column >= 2 && address == machine.fetch) {
                            background = new Color(0xDDD6FE);
                        } else if (column >= 2 && machine.pa >= 0 && address >= machine.pa
                                && address < machine.pa + machine.count) {
                            switch (machine.access) {
                                case READ: background = new Color(0xBFDBFE); break;
                                case WRITE: background = new Color(0xBBF7D0); break;
                                case FAULT: background = new Color(0xFED7AA); break;
                                default: break;
                            }
                        }
                        setBackground(background);
                        setForeground(EMPTY.equals(value) ? MUTED : INK);
                    }
                    return this;
                }
            });
            return new JScrollPane(table);
        }

        private final class MemoryModel extends AbstractTableModel {
            @Override
            public int getRowCount() {
                return FRAMES;
            }

            @Override
            public int getColumnCount() {
                return PAGE_SIZE + 2;
            }

            @Override
            public String getColumnName(int column) {
                if (column == 0) return "Base";
                if (column == 1) return "Frame use";
                return "+" + (column - 2);
            }

            @Override
            public Object getValueAt(int row, int column) {
                if (column == 0) return number(row * PAGE_SIZE, 3);
                if (column == 1) {
                    if (row == machine.ptr) return "Page table";
                    for (int page = 0; page < PAGES; page++) {
                        if (machine.pages[page] == row) return "Virtual page " + page;
                    }
                    return "Free";
                }
                return machine.memory[row * PAGE_SIZE + column - 2];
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


        private final class PagingView extends JComponent {
            private static final int MARGIN = 12;
            private static final int GAP = 10;

            PagingView() {
                setPreferredSize(new Dimension(1000, 466));
            }

            @Override
            protected void paintComponent(Graphics context) {
                super.paintComponent(context);
                Graphics2D g = (Graphics2D) context.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    double amount = progress(System.nanoTime());
                    drawRoute(g, amount);
                    drawPages(g, amount);
                    drawMemory(g, amount);
                } finally {
                    g.dispose();
                }
            }

            private void drawRoute(Graphics2D g, double amount) {
                int width = (getWidth() - MARGIN * 2 - GAP * 2) / 3;
                String[] names = {"Virtual address", "Page table entry", "Physical address"};
                String[] values = {
                    number(machine.va, 2),
                    machine.va < 0 || machine.ptr < 0 ? "·"
                            : number(machine.ptr * PAGE_SIZE + machine.va / PAGE_SIZE, 3),
                    number(machine.pa, 3)
                };
                Color accent = color(machine.access);
                int start = MARGIN + width / 2;
                int end = start + 2 * (width + GAP);
                g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(BORDER);
                g.drawLine(start, 61, end, 61);
                if (machine.va >= 0) {
                    int target = machine.pa < 0 ? (start + end) / 2 : end;
                    double point = start + (target - start) * amount;
                    g.setColor(accent);
                    g.draw(new Line2D.Double(start, 61, point, 61));
                    g.fillOval((int) point - 5, 56, 10, 10);
                }

                for (int i = 0; i < names.length; i++) {
                    int x = MARGIN + i * (width + GAP);
                    g.setColor(Color.WHITE);
                    g.fillRoundRect(x, 4, width, 46, 10, 10);
                    g.setFont(MONO);
                    g.setColor(MUTED);
                    g.drawString(names[i], x + 10, 21);
                    g.setFont(MONO.deriveFont(Font.BOLD, 17f));
                    g.setColor(machine.va < 0 ? INK : accent);
                    g.drawString(values[i], x + 10, 41);
                }
            }

            private void drawPages(Graphics2D g, double amount) {
                g.setFont(MONO.deriveFont(Font.BOLD));
                g.setColor(INK);
                g.drawString("Virtual page → physical frame", MARGIN, 85);
                int width = (getWidth() - MARGIN * 2) / PAGES;
                for (int page = 0; page < PAGES; page++) {
                    int x = MARGIN + page * width;
                    boolean active = machine.va >= 0 && page == machine.va / PAGE_SIZE;
                    box(g, x, 94, width - 5, 32, active ? color(machine.access) : BORDER, active, amount);
                    g.setFont(MONO);
                    g.setColor(INK);
                    g.drawString(page + " → " + number(machine.pages[page], 2), x + 8, 114);
                }
            }

            private void drawMemory(Graphics2D g, double amount) {
                int width = (getWidth() - MARGIN * 2 - GAP * 2) / 3;
                int height = (getHeight() - 163) / 10;
                g.setFont(MONO.deriveFont(Font.BOLD));
                g.setColor(INK);
                g.drawString("Physical memory    30 frames × 10 words", MARGIN, 148);
                for (int frame = 0; frame < FRAMES; frame++) {
                    int x = MARGIN + (frame / 10) * (width + GAP);
                    int y = 156 + (frame % 10) * height;
                    int start = frame * PAGE_SIZE;
                    g.setFont(MONO.deriveFont(10f));
                    g.setColor(frame == machine.ptr ? FETCH : MUTED);
                    g.drawString(number(frame, 2) + (frame == machine.ptr ? " PT" : ""), x, y + 15);
                    int cell = (width - 39) / PAGE_SIZE;
                    for (int word = 0; word < PAGE_SIZE; word++) {
                        int address = start + word;
                        int left = x + 38 + word * cell;
                        boolean fetched = address == machine.fetch;
                        boolean touched = machine.pa >= 0 && address >= machine.pa
                                && address < machine.pa + machine.count && machine.access != Access.NONE;
                        Color accent = touched ? color(machine.access) : FETCH;
                        box(g, left, y, cell - 2, height - 4, accent, fetched || touched, amount);
                        if (fetched && touched && machine.access != Access.FETCH) {
                            g.setColor(FETCH);
                            g.fillRect(left + 3, y + 2, cell - 8, 2);
                        }
                        String value = machine.memory[address];
                        g.setColor(EMPTY.equals(value) ? MUTED : INK);
                        g.drawString(EMPTY.equals(value) ? "····" : value,
                                left + (cell - 2 - g.getFontMetrics().stringWidth(value)) / 2, y + 15);
                    }
                }
            }

            private void box(Graphics2D g, int x, int y, int w, int h, Color accent,
                    boolean active, double amount) {
                g.setColor(Color.WHITE);
                g.fillRoundRect(x, y, w, h, 7, 7);
                if (active) {
                    int alpha = (int) (30 + 95 * Math.sin(amount * Math.PI / 2));
                    g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), alpha));
                    g.fillRoundRect(x, y, w, h, 7, 7);
                }
            }
        }
    }
}
