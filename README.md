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

Click Play to run it or Step to go through it one move at a time. A page fault that can be fixed gets its own step before the instruction continues. Use Speed to change how fast it runs.

To run it without the animation, use the command below. It reads `input.txt` and appends to `out.txt`. For a fresh output file, use `java Phase_2.java input.txt result.txt`.

## Phase 3

Phase 3 adds job queues and scheduling.
