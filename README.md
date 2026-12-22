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
| Printed parts and screws | | see [`hardware/PRINT_GUIDE.md`](hardware/PRINT_GUIDE.md) |

## Quick start

1. **Print and build** the robot: [`hardware/PRINT_GUIDE.md`](hardware/PRINT_GUIDE.md).
   **Which board is A and which is B:** the robot looks the same from the front and the back, so first pick one
   side as the **front** and mark it with tape. Then stand **behind** the robot, facing the front, as if you were
   about to push it:
   - the wheel on your **right hand** side is the **right wheel**, and its board is **board A**
   - the wheel on your **left hand** side is the **left wheel**, and its board is **board B**

   Write **A** and **B** on the boards so you don't mix them up later.
2. **Wire it:** 24 V to both boards; CAN-H to CAN-H, CAN-L to CAN-L, GND to GND between the boards.
   The 24 V power must be **on** whenever a board is plugged into the computer. USB alone does not power it.
3. **Flash both boards** with the same file, in Google Chrome:
   1. Open <https://espressif.github.io/esptool-js/>, click **Connect** and pick the board.
   2. Click **Erase Flash**.
   3. Set **Flash Address** to `0x0` (not `0x1000`), choose `firmware/prebuilt/BalanceBot-firmware.bin`, click **Program**.
      At the end it says `Hard resetting via RTS pin...`. That is normal.
   4. Repeat for the other board.

   **Check that it worked:** the board stays connected and the computer is quiet. If the computer keeps making
   the USB connect/disconnect sound, and the board keeps disappearing from the **Connect** list, the address was
   wrong. The board is not damaged: flash it again at `0x0`.
4. **Give each board its role** (this also sets its node ID):
   1. Open <https://googlechromelabs.github.io/serial-terminal/>, baud rate **115200**, tick **Local echo** and
      **Convert EOL**.
   2. Lines of numbers (`61 0 0000...`) scroll fast. That is the board's status and is normal. Click in the black
      box and type even if you can't see your typing.
   3. Right-wheel board: type `role A`. Left-wheel board: type `role B`. The board answers
      `# role A saved (node 1). Restarting...` and restarts.
   4. Reconnect and type `info` to check:
      `# ROLE A: node 1, right wheel, invert_dir=0` / `# ROLE B: node 2, left wheel, invert_dir=1`

   A freshly flashed board always starts as role A, so board B must always get `role B`.
   Step-by-step instructions are in [`docs/START_HERE.txt`](docs/START_HERE.txt).
5. **Install the app:** copy `app/prebuilt/BalanceBot-app.apk` to the phone, install it, turn on Bluetooth and tap **Connect**.
6. **Test the wheels** (Motors tab, wheels off the ground), then lay the phone flat on the top deck,
   screen up, long side along the wheel axle, and strap it down tightly.
7. **Set upright:** hold the robot straight, tap **Set upright**, then lean it forward. The tilt must go **up**;
   if it goes down, tick **Reverse tilt direction**.
8. **Type in the settings** below, tap **Save to robot**, put it on the floor and tap **START BALANCING**.

The full illustrated guide is in [`docs/BalanceBot-Build-Guide.docx`](docs/BalanceBot-Build-Guide.docx).

## Settings that balanced our robot

The app does not start with these values. Choose the **Output mode first** (Kp, Ki, Kd and I limit are kept
separately for each mode), then type in the rest on the **Tune** tab.

| Setting | Value | What it does |
|---|---|---|
| Output mode | Acceleration | the robot controls how quickly the wheels speed up or slow down |
| Kp | 60 | how hard the wheels push when the robot leans |
| Ki | 83 | fixes a small lean that stays |
| Kd | 40 | stops the robot swinging too far |
| I limit | 3000 | safety limit for Ki |
| Kv | 0.004 | stops the robot rolling away |
| Kx | 0.004 | brings the robot back to where you let it go |
| R | 60 mm | height from the wheel axle to the balance point |
| Max accel | 20000 °/s² | how fast the wheels may speed up |
| Fall angle | 45° | past this lean the robot has fallen and the motors stop |

Kp, Ki and Kd are the three settings of a PID (Proportional–Integral–Derivative) controller.
Every robot is a little different: start with these and change **one setting at a time**.

## Safety

The motors stop when you tap **STOP**, when the robot leans past the fall angle, when the phone goes quiet for
150 ms, when the wheels run at the speed limit for 1.5 s, or when you close the app. Board B stops its wheel if it
hears nothing from board A for 300 ms. Balancing speed is capped at 150 rpm in the firmware.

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
