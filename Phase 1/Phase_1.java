import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

public class Phase_1 {
    private static final int WORD_SIZE = 4;
    private static final int BLOCK_SIZE = 10;
    private static final int MEMORY_SIZE = 100;
    private static final int CARD_SIZE = WORD_SIZE * BLOCK_SIZE;
    private static final String EMPTY_WORD = "@@@@";

    public static void main(String[] args) throws IOException {
        boolean animate = args.length > 0 && args[0].equals("--animate");
        if (args.length > 2 || (args.length > 0 && args[0].startsWith("--") && !animate)) {
            System.err.println("Usage: java Phase_1.java [input [output] | --animate [input]]");
            return;
        }

        Path input = Path.of(animate
                ? (args.length == 2 ? args[1] : "input.txt")
                : (args.length > 0 ? args[0] : "input.txt"));
        Simulator simulator = new Simulator(Files.readAllLines(input));
        if (animate) {
            SwingUtilities.invokeLater(() -> new Player(input, simulator).setVisible(true));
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
            while (!simulator.finished) {
                simulator.step();
                if (simulator.emitted != null) {
                    writer.write(simulator.emitted);
                }
            }
        }
    }

    // Each step handles one control card, program card, or CPU instruction.
    private static final class Simulator {
        private enum Mode { BETWEEN_JOBS, LOADING, EXECUTING, DRAINING }

        private final List<String> deck;
        private final String[] memory = new String[MEMORY_SIZE];
        private Mode mode = Mode.BETWEEN_JOBS;
        private int nextCard;
        private int loadAddress;
        private int ic;
        private int si;
        private boolean flag;
        private boolean finished;
        private String ir = EMPTY_WORD;
        private String register = EMPTY_WORD;
        private String job = "—";
        private String card = "";
        private String event = "Ready to read the deck.";
        private String emitted;
        private int fetchAddress = -1;
        private int accessAddress = -1;
        private int accessLength;
        private boolean writing;

        Simulator(List<String> deck) {
            this.deck = deck;
            Arrays.fill(memory, EMPTY_WORD);
        }

        void step() {
            emitted = null;
            fetchAddress = -1;
            accessAddress = -1;
            si = 0;
            if (mode == Mode.EXECUTING) {
                execute();
                return;
            }
            if (nextCard == deck.size()) {
                if (mode != Mode.BETWEEN_JOBS) {
                    throw error("Missing $END for job " + job);
                }
                finished = true;
                event = "Deck complete.";
                return;
            }

            card = deck.get(nextCard++);
            if (mode == Mode.BETWEEN_JOBS && card.startsWith("$AMJ")) {
                Arrays.fill(memory, EMPTY_WORD);
                loadAddress = 0;
                ic = 0;
                ir = EMPTY_WORD;
                register = EMPTY_WORD;
                flag = false;
                job = card.substring(4, Math.min(8, card.length())).trim();
                mode = Mode.LOADING;
                event = "$AMJ  ·  Initialized job " + job;
            } else if (mode == Mode.LOADING && card.startsWith("$DTA")) {
                mode = Mode.EXECUTING;
                event = "$DTA  ·  Begin execution at address 00";
            } else if (mode == Mode.DRAINING && card.startsWith("$END")) {
                mode = Mode.BETWEEN_JOBS;
                event = "$END  ·  Finished job " + job;
            } else if (mode == Mode.DRAINING) {
                event = "Skipped unused data card.";
            } else if (mode == Mode.LOADING && !card.startsWith("$")) {
                loadProgram();
            } else {
                throw error("Unexpected card " + card);
            }
        }

        private void loadProgram() {
            checkCardSize(card);
            int start = loadAddress;
            int padding = card.indexOf('@');
            int end = padding < 0 ? card.length() : padding;
            for (int offset = 0; offset < end;) {
                if (loadAddress == MEMORY_SIZE) {
                    throw error("Program exceeds available memory");
                }
                int length = card.charAt(offset) == 'H' ? 1 : WORD_SIZE;
                int next = Math.min(offset + length, end);
                memory[loadAddress++] = padWord(card.substring(offset, next));
                offset = next;
            }
            access(start, loadAddress - start, true);
            event = "Loaded " + accessLength + " instruction word(s) into memory.";
        }

        private void execute() {
            // Phase 1's original instruction-fetch range ends before address 90.
            if (ic >= 90 || memory[ic].charAt(0) == '@') {
                mode = Mode.DRAINING;
                event = "Stopped at the end of executable memory.";
                return;
            }

            fetchAddress = ic;
            ir = memory[ic++];
            String opcode = ir.substring(0, 2);
            if (ir.charAt(0) == 'H') {
                si = 3;
                emitted = "\n\n";
                mode = Mode.DRAINING;
                event = "H  ·  Halt";
                return;
            }

            int address = operand();
            switch (opcode) {
                case "LR":
                    register = memory[address];
                    access(address, 1, false);
                    event = ir + "  ·  Load register from memory";
                    break;
                case "SR":
                    memory[address] = register;
                    access(address, 1, true);
                    event = ir + "  ·  Store register in memory";
                    break;
                case "CR":
                    flag = register.equals(memory[address]);
                    access(address, 1, false);
                    event = ir + "  ·  Compare register with memory → C = " + flag;
                    break;
                case "BT":
                    if (flag) {
                        ic = address;
                    }
                    event = ir + (flag ? "  ·  Branch taken" : "  ·  Branch skipped");
                    break;
                case "GD":
                    si = 1;
                    readBlock(address - address % BLOCK_SIZE);
                    break;
                case "PD":
                    si = 2;
                    printBlock(address - address % BLOCK_SIZE);
                    break;
                default:
                    throw error("Unknown instruction " + ir + " at address " + fetchAddress);
            }
        }

        private int operand() {
            char tens = ir.charAt(2);
            char ones = ir.charAt(3);
            if (tens < '0' || tens > '9' || ones < '0' || ones > '9') {
                throw error("Invalid address in " + ir);
            }
            return (tens - '0') * BLOCK_SIZE + ones - '0';
        }

        private void readBlock(int start) {
            if (nextCard == deck.size() || deck.get(nextCard).startsWith("$END")) {
                throw error("GD requested a data card beyond the end of the job");
            }
            card = deck.get(nextCard++);
            checkCardSize(card);
            int padding = card.indexOf('@');
            int end = padding < 0 ? card.length() : padding;
            int address = start;
            for (int offset = 0; offset < end; offset += WORD_SIZE) {
                String part = card.substring(offset, Math.min(offset + WORD_SIZE, end));
                // GD overwrites only the characters supplied by the card.
                memory[address] = part + memory[address].substring(part.length());
                address++;
            }
            access(start, BLOCK_SIZE, true);
            event = ir + "  ·  Read data card into memory";
        }

        private void printBlock(int start) {
            StringBuilder line = new StringBuilder(CARD_SIZE + 1);
            for (int address = start; address < start + BLOCK_SIZE; address++) {
                String word = memory[address];
                for (int i = 0; i < WORD_SIZE; i++) {
                    char character = word.charAt(i);
                    if (character != '@') {
                        line.append(character);
                    }
                }
            }
            emitted = line.append('\n').toString();
            access(start, BLOCK_SIZE, false);
            event = ir + "  ·  Print memory block";
        }

        private void access(int address, int length, boolean write) {
            accessAddress = address;
            accessLength = length;
            writing = write;
        }

        private void checkCardSize(String value) {
            if (value.length() > CARD_SIZE) {
                throw error("Card exceeds " + CARD_SIZE + " characters");
            }
        }

        private IllegalArgumentException error(String reason) {
            return new IllegalArgumentException("Card " + nextCard + ": " + reason);
        }

        private static String padWord(String word) {
            return word + EMPTY_WORD.substring(word.length());
        }
    }

    private static final class Player extends JFrame {
        private static final Color BACKGROUND = new Color(0xF1F5F9);
        private static final Color INK = new Color(0x142337);
        private static final Color MUTED = new Color(0x45576D);
        private static final Color FETCH = new Color(0xDDD6FE);
        private static final Color READ = new Color(0xBFDBFE);
        private static final Color WRITE = new Color(0xBBF7D0);
        private static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 15);

        private final JLabel source = new JLabel();
        private final JLabel status = new JLabel();
        private final JLabel[] cpu = new JLabel[6];
        private final JTextArea card = textArea();
        private final JTextArea output = textArea();
        private final JButton play = new JButton("Play");
        private final JButton step = new JButton("Step");
        private final Timer timer = new Timer(500, event -> advance());
        private final MemoryModel model = new MemoryModel();
        private Simulator simulator;
        private Path input;

        Player(Path input, Simulator simulator) {
            super("Phase 1 | Operating System Simulator");
            this.input = input;
            this.simulator = simulator;
            setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

            JPanel root = new JPanel(new BorderLayout(0, 14));
            root.setBackground(BACKGROUND);
            root.setBorder(new EmptyBorder(18, 22, 18, 22));
            setContentPane(root);

            JLabel title = new JLabel("Phase 1 Simulator");
            title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            title.setForeground(INK);
            source.setForeground(MUTED);
            JPanel heading = new JPanel(new GridLayout(2, 1, 0, 3));
            heading.setOpaque(false);
            heading.add(title);
            heading.add(source);

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.add(heading, BorderLayout.CENTER);
            top.add(controls(), BorderLayout.EAST);
            root.add(top, BorderLayout.NORTH);

            JPanel workspace = new JPanel(new BorderLayout(0, 12));
            workspace.setOpaque(false);
            workspace.add(registers(), BorderLayout.NORTH);
            workspace.add(memoryPanel(), BorderLayout.CENTER);

            JPanel io = new JPanel(new GridLayout(1, 2, 12, 0));
            io.setOpaque(false);
            io.add(textPanel("Current input card", card));
            io.add(textPanel("Printer output", output));
            workspace.add(io, BorderLayout.SOUTH);
            root.add(workspace, BorderLayout.CENTER);

            status.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            root.add(status, BorderLayout.SOUTH);
            refresh();
            pack();
            setMinimumSize(new Dimension(900, 650));
            setLocationByPlatform(true);
        }

        private JPanel controls() {
            JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
            controls.setOpaque(false);
            JButton open = new JButton("Open deck…");
            open.addActionListener(event -> openDeck());
            JButton reset = new JButton("Reset");
            reset.addActionListener(event -> reset(input, simulator.deck));
            play.addActionListener(event -> {
                if (timer.isRunning()) {
                    pause();
                } else {
                    play.setText("Pause");
                    timer.start();
                }
            });
            step.addActionListener(event -> {
                pause();
                advance();
            });
            JComboBox<String> speed = new JComboBox<>(new String[]{"Slow", "Normal", "Fast"});
            speed.setSelectedIndex(1);
            speed.addActionListener(event -> {
                int delay = new int[]{1000, 500, 120}[speed.getSelectedIndex()];
                timer.setDelay(delay);
                timer.setInitialDelay(delay);
                if (timer.isRunning()) {
                    timer.restart();
                }
            });
            controls.add(open);
            controls.add(reset);
            controls.add(step);
            controls.add(play);
            controls.add(new JLabel("Speed"));
            controls.add(speed);
            return controls;
        }

        private JPanel registers() {
            JPanel row = new JPanel(new GridLayout(1, cpu.length, 8, 0));
            row.setOpaque(false);
            String[] names = {"Job", "IC · Next address", "IR · Instruction",
                    "R · Register", "C · Compare flag", "SI · Interrupt"};
            for (int i = 0; i < cpu.length; i++) {
                JPanel tile = new JPanel(new BorderLayout(0, 4));
                tile.setBackground(Color.WHITE);
                tile.setBorder(new EmptyBorder(7, 10, 7, 10));
                JLabel label = new JLabel(names[i]);
                label.setForeground(MUTED);
                tile.add(label, BorderLayout.NORTH);
                cpu[i] = new JLabel();
                cpu[i].setFont(MONO.deriveFont(Font.BOLD, 18));
                cpu[i].setForeground(INK);
                tile.add(cpu[i], BorderLayout.CENTER);
                row.add(tile);
            }
            return row;
        }

        private JPanel memoryPanel() {
            JTable table = new JTable(model);
            table.setRowHeight(25);
            table.setFocusable(false);
            table.setCellSelectionEnabled(false);
            table.getTableHeader().setReorderingAllowed(false);
            table.getTableHeader().setResizingAllowed(false);
            table.setGridColor(BACKGROUND);
            table.getColumnModel().getColumn(0).setMaxWidth(48);
            DefaultTableCellRenderer renderer = new DefaultTableCellRenderer() {
                @Override
                public Component getTableCellRendererComponent(JTable grid, Object value,
                        boolean selected, boolean focus, int row, int column) {
                    super.getTableCellRendererComponent(grid, value, false, false, row, column);
                    int address = row * BLOCK_SIZE + column - 1;
                    Color fill = column == 0 ? BACKGROUND : Color.WHITE;
                    if (column > 0) {
                        if (address == simulator.fetchAddress) {
                            fill = FETCH;
                        } else if (simulator.accessAddress >= 0 && address >= simulator.accessAddress
                                && address < simulator.accessAddress + simulator.accessLength) {
                            fill = simulator.writing ? WRITE : READ;
                        }
                    }
                    setBackground(fill);
                    setForeground(EMPTY_WORD.equals(value) ? MUTED : INK);
                    return this;
                }
            };
            renderer.setFont(MONO);
            renderer.setHorizontalAlignment(SwingConstants.CENTER);
            table.setDefaultRenderer(Object.class, renderer);
            table.addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent event) {
                    int column = table.columnAtPoint(event.getPoint());
                    int row = table.rowAtPoint(event.getPoint());
                    table.setToolTipText(row >= 0 && column > 0
                            ? "Address " + addressLabel(row * BLOCK_SIZE + column - 1) : null);
                }
            });

            JPanel panel = new JPanel(new BorderLayout(0, 5));
            panel.setOpaque(false);
            JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
            header.setOpaque(false);
            header.add(new JLabel("Memory · 100 words × 4 characters"));
            addKey(header, "Instruction fetched", FETCH);
            addKey(header, "Read", READ);
            addKey(header, "Write", WRITE);
            panel.add(header, BorderLayout.NORTH);

            JScrollPane scroll = new JScrollPane(table);
            scroll.setPreferredSize(new Dimension(900, 277));
            panel.add(scroll, BorderLayout.CENTER);
            return panel;
        }

        private static void addKey(JPanel header, String text, Color color) {
            JLabel key = new JLabel(text);
            key.setOpaque(true);
            key.setBackground(color);
            key.setBorder(new EmptyBorder(2, 7, 2, 7));
            header.add(key);
        }

        private static JTextArea textArea() {
            JTextArea area = new JTextArea(4, CARD_SIZE);
            area.setFont(MONO);
            area.setForeground(INK);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setBorder(new EmptyBorder(6, 8, 6, 8));
            return area;
        }

        private static JPanel textPanel(String title, JTextArea area) {
            JPanel panel = new JPanel(new BorderLayout(0, 5));
            panel.setOpaque(false);
            panel.add(new JLabel(title), BorderLayout.NORTH);
            panel.add(new JScrollPane(area), BorderLayout.CENTER);
            return panel;
        }

        private void openDeck() {
            pause();
            JFileChooser chooser = new JFileChooser(input.toAbsolutePath().getParent().toFile());
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                Path selected = chooser.getSelectedFile().toPath();
                try {
                    reset(selected, Files.readAllLines(selected));
                } catch (IOException failure) {
                    JOptionPane.showMessageDialog(this, failure.getMessage(), "Cannot open deck",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        }

        private void reset(Path path, List<String> deck) {
            pause();
            input = path;
            simulator = new Simulator(deck);
            output.setText("");
            refresh();
        }

        private void pause() {
            timer.stop();
            play.setText("Play");
        }

        private void advance() {
            try {
                simulator.step();
                if (simulator.emitted != null) {
                    output.append(simulator.emitted);
                    output.setCaretPosition(output.getDocument().getLength());
                }
            } catch (IllegalArgumentException failure) {
                simulator.finished = true;
                simulator.event = failure.getMessage();
            }
            if (simulator.finished) {
                pause();
            }
            refresh();
        }

        private void refresh() {
            source.setText(input.getFileName() + "  ·  Card " + simulator.nextCard + " / "
                    + simulator.deck.size());
            source.setToolTipText(input.toAbsolutePath().toString());
            cpu[0].setText(simulator.job);
            cpu[1].setText(addressLabel(simulator.ic));
            cpu[2].setText(simulator.ir);
            cpu[3].setText(simulator.register);
            cpu[4].setText(Boolean.toString(simulator.flag));
            cpu[5].setText(Integer.toString(simulator.si));
            if (!card.getText().equals(simulator.card)) {
                card.setText(simulator.card);
            }
            status.setText(simulator.event);
            play.setEnabled(!simulator.finished);
            step.setEnabled(!simulator.finished);
            model.fireTableDataChanged();
        }

        private static String addressLabel(int address) {
            return address < 10 ? "0" + address : Integer.toString(address);
        }

        private final class MemoryModel extends AbstractTableModel {
            @Override
            public int getRowCount() {
                return MEMORY_SIZE / BLOCK_SIZE;
            }

            @Override
            public int getColumnCount() {
                return BLOCK_SIZE + 1;
            }

            @Override
            public String getColumnName(int column) {
                return column == 0 ? "Base" : "+" + (column - 1);
            }

            @Override
            public Object getValueAt(int row, int column) {
                int base = row * BLOCK_SIZE;
                return column == 0 ? addressLabel(base) : simulator.memory[base + column - 1];
            }
        }
    }
}
