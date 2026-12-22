# Printing the Balance Bot on a Bambu Lab H2S

Every fit (holes, motor boss, shaft bore, nut slots, tire-to-rim) has **0.1 mm clearance per side**.
Every part is already turned the right way up. **No supports needed** on any part.

## The 3 plates

| File | Material | Parts |
|---|---|---|
| `plate1_PETG_frame.3mf` | PETG | frame |
| `plate2_PETG_wheels_topdeck.3mf` | PETG | 2 wheel rims, top deck |
| `plate3_TPU_tires.3mf` | TPU 95A | 2 tires |

The top deck can be printed (plate 2) **or** laser-cut from 3 mm acrylic ([`cad/top_deck_acrylic_3mm.dxf`](cad/top_deck_acrylic_3mm.dxf)).
Same holes either way.

## Open in Bambu Studio

1. **File → Import → Import 3MF/STL** and pick a plate file. Click **"No"** if it asks to load it as a project
   with settings; the geometry and layout come in exactly as placed.
2. Printer: **Bambu Lab H2S, 0.4 mm nozzle**.
3. Set the filament and settings below, then **Slice** and **Print**.

Single parts are also in `stl/` if you want to print one again.

## Settings

**PETG (plates 1 and 2)** — Bambu PETG HF or any PETG
- Process: **0.20 mm Standard**
- Wall loops: **4** (the frame and wheels take the motor torque)
- Top / bottom shell layers: 5 / 4
- Sparse infill: **25 % gyroid**
- Supports: **off**
- Brim: auto (or off; parts have flat bases)
- X-Y hole compensation: 0 (the 0.1 mm clearance is already in the model)

**TPU (plate 3)** — Bambu TPU 95A HF or any 95A TPU
- **Feed TPU from the external spool holder, not the AMS.**
- Process: **0.20 mm Standard**
- Wall loops: 3, sparse infill: **20 % gyroid** (soft grip)
- Supports: off

## If a fit is too tight or too loose

Printers vary slightly. Print one **wheel rim first** and push it onto the motor shaft:
- Too tight → in Bambu Studio set **X-Y hole compensation = 0.05 mm** and reprint.
- Too loose → set it to **−0.05 mm**.
Use the same value for the other plates.

## Hardware to buy

| Item | Qty | Where it goes |
|---|---|---|
| M3 × 8 socket screws | 8 | motors to frame side walls (4 per motor) |
| M3 heat-set inserts (M3 × 4 mm, Ø 5 mm OD) | 4 | top of the frame's corner columns (press in with a soldering iron at ~220 °C) |
| M3 × 8 screws | 4 | through the top deck into the inserts |
| M3 nuts | 2 | drop into the slot on top of each wheel hub |
| M3 × 10 grub (set) screws | 2 | through the nut onto the flat of each motor shaft |
| Velcro straps (or strong double-sided tape) | 2 | hold the phone flat on the top deck |

## Assembly order

1. Press the 4 heat-set inserts into the frame's corner columns.
2. Bolt both motors (with CANStepper boards fitted) into the side walls, shafts pointing out.
3. Stretch a TPU tire onto each rim (warm it in hot water if it's stiff).
4. Drop an M3 nut into each hub slot, push the wheel onto the shaft with the **flat facing the nut**,
   and tighten the grub screw through the gap between hub and rim.
5. Screw the top deck straight onto the frame's 4 corner inserts with the 4 M3 × 8 screws.
6. Lay the phone flat on the top deck, screen up, with its long side along the wheel axle,
   and strap or tape it down tightly.
