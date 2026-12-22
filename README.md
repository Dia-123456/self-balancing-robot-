# Balance Bot

**A 3D-printed robot that balances on two wheels, using your Android phone as its tilt sensor.**

![Balance Bot](docs/images/robot.png)

![The finished robot with the phone strapped on top, powered from a 24 V bench supply](docs/images/robot-photo.jpg)

The phone lies flat on top of the robot and senses when it starts to lean. It sends this to the motor
board over Bluetooth. The board then turns the two wheels to move them back under the robot, so it stays
upright. It does this 200 times every second.

You don't need a separate tilt sensor, because the phone does that job. The phone app is also used to start
and stop the robot, change its settings and see how each run went.

## How it works

![How it works](docs/images/how-it-works.png)

- **Phone:** feels how much the robot leans and sends it to board A over Bluetooth.
- **Board A** (right wheel, node 1): the brain. Runs the balance controller (PID) and works out a speed for each wheel.
- **Board B** (left wheel, node 2): turns its wheel at the speed board A sends it over the CAN cable.
- Both boards run **the same firmware**. One serial command (`role A` / `role B`) decides which board is which.

## What's in this repository

| Folder | What is inside |
|---|---|
| [`firmware/prebuilt/`](firmware/prebuilt) | `BalanceBot-firmware.bin`, ready to flash on **both** motor boards |
| [`firmware/BalanceBot/`](firmware/BalanceBot) | Firmware source (Arduino): CANStepper firmware 1.12 + `Balance.h` balance add-on |
| [`app/prebuilt/`](app/prebuilt) | `BalanceBot-app.apk`, the Android app, ready to install |
| [`app/android-app/`](app/android-app) | Android app source (Kotlin, no extra libraries) |
| [`hardware/stl/`](hardware/stl) | Single parts: frame, wheel rim, TPU tyre, top deck |
| [`hardware/plates/`](hardware/plates) | Parts laid out on 3 plates (frame / rims + top deck / tyres) |
| [`hardware/print-profiles-H2S/`](hardware/print-profiles-H2S) | Bambu Studio projects for the Bambu Lab H2S |
| [`hardware/cad/`](hardware/cad) | Full assembly (STEP) and top deck outline for laser cutting (DXF) |
| [`hardware/PRINT_GUIDE.md`](hardware/PRINT_GUIDE.md) | Print settings, hardware list and assembly order |
| [`docs/`](docs) | Full build guide (Word), `START_HERE.txt` and images |

## What you need

| Part | Qty | Notes |
|---|---|---|
| NEMA17 stepper motor with CANStepper board | 2 | one for each wheel ([buy here](https://amzn.in/d/0a7OZeQK)) |
| 24 V power supply, 3 A or more | 1 | powers both boards and motors. A weak supply makes the motors stall |
| Thin, light power cable, about 1.5 m | 1 | the robot stays plugged in. A heavy cable will pull it over |
| 3 thin wires, about 20 cm, twisted together | 1 set | CAN-H, CAN-L and GND between the two boards |
| Android phone, Android 8 or newer, with a gyroscope | 1 | almost every phone works |
| USB-C cable and a computer with Google Chrome | 1 | to set up the boards |
| Printed parts | | see below |

**Screws and other small parts**
- 8 × M3 × 8 mm screws, to hold the motors
- 4 × M3 heat-set inserts (M3 × 4 mm, 5 mm outside) and 4 × M3 × 8 mm screws, to hold the top plate
- 2 × M3 grub screws and 2 × M3 nuts, to hold the wheels
- 2 × velcro straps, or strong double-sided tape, to hold the phone

**Printer settings:** 0.2 mm layers, 4 walls, **25 %** gyroid infill, supports **off**
(TPU tyres: 3 walls and 20 % infill, so they stay soft). Print the body with the floor on the print bed.
Print the wheels and tyres lying flat. Bambu Lab H2S details: [`hardware/PRINT_GUIDE.md`](hardware/PRINT_GUIDE.md).

**All the software as one download:** [BalanceBot-Software.zip on Google Drive](https://drive.google.com/file/d/1-0GY42pVw1MOXCS6zIuZTijbSQeEZRcW/view?usp=drive_link)
(the same firmware and app as in this repository).

## How to build it

These are the same steps as the illustrated guide, [`docs/BalanceBot-Build-Guide.docx`](docs/BalanceBot-Build-Guide.docx).

### Step 1: Print the parts
1. Print the body, 2 wheels and 2 tyres.
2. Print the top plate, or laser-cut it from 3 mm acrylic.
3. Pull each tyre over its wheel. **Tip:** put the tyre in warm water first. It becomes soft and goes on more easily.
4. Use a hot soldering iron (about 220 °C) to push the 4 heat-set inserts into the tops of the 4 corner posts of the body.

### Step 2: Fit the motors
1. Put each motor inside the body, against a side wall. The motor's shaft goes out through the big round hole. The board points to the middle.
2. Screw each motor in place with 4 screws from the outside.

The two motors face opposite ways. **This is correct.** The software fixes it later.

**Mark the boards now.** Stand behind the robot. Put a piece of tape on the **right** board and write **A**.
Write **B** on the **left** board. (The robot looks the same from the front and the back, so first pick one side as
the front. "Behind" means facing that front, as if you were about to push the robot.)

### Step 3: Fit the wheels
1. Put an M3 nut into the slot on top of the wheel hub.
2. Push the wheel onto the motor shaft, with the **flat side of the shaft facing the nut**. Leave a 2 mm gap between the wheel and the body.
3. Screw the M3 grub screw through the nut until it presses on the flat side of the shaft, and tighten it. If the screw presses on the round side, the wheel will slip.

### Step 4: Connect the wires
1. **Power:** connect 24 V to both boards.
2. **Board to board:** connect the 3 wires between the two boards: CAN-H to CAN-H, CAN-L to CAN-L, GND to GND. Twist the 3 wires together.

You don't need to change any switches on the boards.

> **Important:** the 24 V power must be ON whenever the board is plugged into the computer. USB alone does not power the board.

### Step 5: Put the software on the boards
Both boards get the same firmware file: [`firmware/prebuilt/BalanceBot-firmware.bin`](firmware/prebuilt).
There is no separate file for board A and board B. The role command in Part 2 is what makes them different, and it
also sets each board's node ID. You only need Google Chrome. Connect one board at a time, with the 24 V power ON.

**Part 1: Put the firmware on both boards**
1. Switch ON the 24 V power.
2. Plug board A (right wheel) into the computer with the USB-C cable.
3. In Chrome, open: <https://espressif.github.io/esptool-js/>
4. Click **Connect** and pick the board from the list.
5. Click **Erase Flash**. Wait until it finishes.
6. In the box under **Flash Address**, delete `0x1000` and type `0x0`. **Check it twice.** If you leave `0x1000`, the board will not start.
7. Next to it, click **Choose File** and pick `BalanceBot-firmware.bin`.
8. Click **Program**. Wait until it says it is done. The last line says `Hard resetting via RTS pin...` That is normal: the board restarts with the new firmware.
9. Click **Disconnect** and unplug board A. Plug in board B (left wheel) and do steps 4 to 8 again with the same file.

> **How to know it worked:** after **Program**, the board stays connected and the computer is quiet. If the computer
> keeps making the USB "connect / disconnect" sound, and the board keeps disappearing from the **Connect** list, the
> address was wrong. The board is not damaged: flash it again with `0x0`.

**Part 2: Set the role and node ID of each board**

The two boards talk over the CAN cable, so each one needs its own node ID. You don't type the node number yourself.
The role command sets it for you:
- `role A` → node 1, right wheel. The brain: it talks to the phone and drives board B
- `role B` → node 2, left wheel. It follows board A's commands

1. In Chrome, open: <https://googlechromelabs.github.io/serial-terminal/>
2. Set **Baud rate** to **115200**. Tick **Local echo**, so you can see what you type, and tick **Convert EOL**, so the lines are neat.
3. Plug in board A (right wheel). Click **Connect** and pick the board.
4. Click once in the big black box. Lines of numbers (like `61 0 0000...`) move fast on the screen. That is normal: the board is sending its status. You don't need to see your typing. Just type `role A` and press Enter. The board answers `# role A saved (node 1). Restarting...`
5. The board restarts, so the numbers stop for a moment and the connection drops. That is normal. Click **Disconnect**, then **Connect** again and pick the board.
6. Type `info` and press Enter to check. Look for the line that starts with `#`. It must start with: `# ROLE A: node 1, right wheel, invert_dir=0`
7. Click **Disconnect** and unplug board A. Plug in board B (left wheel) and do steps 3 to 6 again, but type `role B`. The `info` answer must start with: `# ROLE B: node 2, left wheel, invert_dir=1`

`invert_dir=1` on board B is correct. Its motor faces the other way (Step 2), and this setting makes both wheels roll
forward for the same command. The boards remember their role after you switch them off.

> **Important:** never give both boards the same role. They would get the same node ID and could not work together.
> A freshly flashed board always starts as role A, so board B must always get `role B`. If you ever flash a board
> again with Erase Flash, its role is erased too, so do Part 2 again for that board.

A plain-text copy of these software steps is in [`docs/START_HERE.txt`](docs/START_HERE.txt).

### Step 6: Put the app on the phone
1. Copy [`app/prebuilt/BalanceBot-app.apk`](app/prebuilt) to your phone.
2. Tap it to install. If the phone asks, allow it.
3. Turn on Bluetooth. Open the app. Tap **Connect**.

### Step 7: Test the wheels
1. Lift the robot. **The wheels must not touch anything.**
2. In the app, open the **Motors** tab.
3. Turn each wheel slowly, one at a time.
4. Check that **both wheels roll forward** when you choose the same direction.

Tap **STOP ALL** to stop both wheels.

### Step 8: Put the phone on top
1. Screw the top plate onto the 4 corner posts.
2. Lay the phone flat on it, screen up, with its long side going from wheel to wheel.
3. Strap or tape the phone down **tightly**.

If the phone can move, the robot will think it is falling.

### Step 9: Teach the robot what "straight" is
This step is very important. If you skip it, the robot will drive away from its fall instead of catching it.
1. Keep the wheels off the ground.
2. Hold the robot straight up. In the app, tap **Set upright**. The tilt number should show about 0.
3. Lean the robot **forward** a little and watch the tilt number:
   - It goes **up** (above 0): good.
   - It goes **down** (below 0): tick **Reverse tilt direction**. This only means your phone is turned the other way. Both ways are fine.

### Step 10: Type in the settings
Open the **Tune** tab. Choose the **Output mode first**, then type in the settings in the table below.
Then tap **Save to robot**. The robot now remembers them, even after you switch it off.

### Step 11: Let it balance!
1. Put the robot on a flat floor.
2. Hold it straight up.
3. Tap **START BALANCING**.
4. Slowly let go. Keep your hands close.

**It will fall many times at first. That is normal.** Every try is saved in the app's **Runs** tab. After some tries,
it will stand by itself. That moment is the best part!

## Settings that balanced our robot

The app does not start with these values. On the **Tune** tab, choose the **Output mode first** (Kp, Ki, Kd and
I limit are kept separately for each mode), type in the rest, then tap **Save to robot**.

| Setting | Value | What it does |
|---|---|---|
| Output mode | Acceleration | choose this first. The robot controls how quickly the wheels speed up or slow down. Our numbers only work in this mode |
| Kp | 60 | how hard the wheels push when the robot leans. Too low: it falls. Too high: it wobbles |
| Ki | 83 | fixes a small lean that stays. Useful if the phone is not exactly in the middle |
| Kd | 40 | stops the robot swinging too far. Too high: the robot shakes |
| I limit | 3000 | a safety limit for Ki. It stops Ki from pushing too hard |
| Kv | 0.004 | stops the robot rolling away across the room |
| Kx | 0.004 | brings the robot back to where you let it go |
| R | 60 mm | the height from the wheel axle to the robot's balance point. If your phone is heavier, this may be different |
| Max accel | 20000 °/s² | how fast the wheels can speed up. It must be high, or the robot cannot catch a big lean |
| Fall angle | 45° | if the robot leans more than this, it has fallen. The motors stop |

We found these numbers by testing on the real robot many times, changing one setting at a time until it stood steadily.
Kp, Ki and Kd are the three settings of a PID (Proportional–Integral–Derivative) controller.
Every robot is a little different: start with these and change **one setting at a time**.

## How to stop the robot

Tap **STOP** in the app at any time. The robot also stops by itself when:
- it falls over (leans more than 45°)
- the phone stops talking to it (150 ms)
- the wheels get stuck (at the speed limit for 1.5 s)
- you close the app

Board B stops its wheel if it hears nothing from board A for 300 ms. Balancing speed is capped at 150 rpm in the firmware.

## Problems and fixes

| Problem | What to do |
|---|---|
| The wheels spin very fast as soon as you tap START | Do Step 9 again. The tilt direction is probably wrong |
| One wheel turns the wrong way | The boards may have the wrong roles. Type `info` on each board and check Step 5, Part 2: right wheel = `role A`, left wheel = `role B` |
| The robot rolls slowly to one side, then falls | Tap **Set upright** again while you hold the robot very straight |
| The robot shakes fast | Make **Kd** a little smaller |
| The robot leans slowly and then falls | Make **Kp** a little bigger, for example 60 to 70 |
| Both wheels stop suddenly during a hard catch | Your power supply may be too weak. Use 24 V, 3 A or more |
| The app says "Signal lost" | Keep the phone close, keep the app open, and check the phone is strapped down tightly |

Every robot is a little different. Your phone and your build are not the same as ours. Use our settings to start,
then change **one setting at a time**.

## Building from source

**Firmware** (Arduino IDE or arduino-cli)
- Board package: **esp32 by Espressif** (tested with 3.3.12), board **ESP32C3 Dev Module**
- **USB CDC On Boot: Enabled**, **Partition Scheme: Huge APP (3MB No OTA/1MB SPIFFS)**
- Libraries: **FastAccelStepper** (2.0.1) and **TMC2209** (10.1.1)

```
arduino-cli compile --fqbn "esp32:esp32:esp32c3:CDCOnBoot=cdc,PartitionScheme=huge_app" firmware/BalanceBot
```

After compiling, you can update a board **without losing its role** by writing only the program file
(`BalanceBot.ino.bin`) at `0x10000`, without Erase Flash. The prebuilt file in `firmware/prebuilt/` is the
full image and always goes at `0x0`.

**Android app:** open `app/android-app/` in Android Studio (Gradle 8.7, Android Gradle Plugin 8.5.2, Kotlin 1.9.24,
min SDK 26).

## Links

- CANStepper documentation: <https://docs.grafito.in>

## License

[MIT](LICENSE)
