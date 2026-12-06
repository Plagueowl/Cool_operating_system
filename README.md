# Cool_operating_system

A simple operating system simulator made in Java. It simulates the CPU, memory, flags and input and output.

## Phase 1

Phase 1 handles simple input and output. Run this from the Phase 1 folder to open the animation.

```powershell
java Phase_1.java --animate
```

You need JDK 11 or newer. Swing comes with Java.

Click Play to run the program or Step to go through it one move at a time. You can see the CPU registers, flags, memory, input cards and printer output. Purple shows the instruction being fetched, blue shows a memory read and green shows a write.

Use Open deck to load another input file. Use Reset to start the same input again.

To run it without the animation, use this command. It reads `input.txt` and appends to `out.txt`.

```powershell
java Phase_1.java
```

To write a fresh output file, give it an input file and an output file.

```powershell
java Phase_1.java input.txt result.txt
```

## Phase 2

Phase 2 adds paging, page faults and time and line limits. Run this from the Phase 2 folder to open the animation.

```powershell
java Phase_2.java --animate
```

You can see each virtual address move through the page table to physical memory. The window also shows the CPU registers, flags, interrupts, time and line counts and printer output.

Open **Full memory** to see all 300 memory words and which page uses each frame. The table updates while you play or step. To find an address, add the column number to the base.

Click Play to run it or Step to go through it one move at a time. A page fault that can be fixed gets its own step before the instruction continues. Use Speed to change how fast it runs.

To run it without the animation, use the command below. It reads `input.txt` and appends to `out.txt`. For a fresh output file, use `java Phase_2.java input.txt result.txt`.

## Phase 3

Phase 3 adds job queues, scheduling and three channels for the card reader, printer and drum. Run this from the Phase 3 folder to open the animation. It uses Swing and Java 2D from the JDK.

```powershell
java Phase_3.java --animate
```

Click Play or Step to watch jobs move between queues. The CPU gives each ready job up to nine ticks before moving it to the back of the ready queue. A job waiting for input or output gives up the CPU so another job can run.

Open **Full memory** to see all 300 RAM words. Open **Full drum** to see all 500 drum words. Both tabs show which job owns each frame or track. You can keep playing or stepping while a tab is open.

The included Phase 3 input has one job. Use Open deck to try another file, or run this with the Phase 2 input to see several jobs.

```powershell
java Phase_3.java --animate "../Phase 2/input.txt"
```

Run `java Phase_3.java` to read `input3.txt` and append to `out3.txt` and `state.txt`. For fresh files use `java Phase_3.java input3.txt result.txt runstate.txt`. The state path is optional when you give an output path.
