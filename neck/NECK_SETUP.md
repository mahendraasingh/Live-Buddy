# Orbit neck: wiring, flashing and first test

The neck is the Yahboom 2-DOF pan/tilt kit (metal servos, no control board) driven by an
ESP32 dev board. The phone talks to the ESP32 over Bluetooth; the ESP32 drives both servos.
No Arduino Uno, Raspberry Pi or Bluetooth pairing needed.

## Parts

| Part | Notes |
|---|---|
| Yahboom 2-DOF pan/tilt kit | Turn servo (bottom, 270°) + tilt servo (top, 180°) |
| ESP32 dev board (AYWHP, ESP32-WROOM) | Powered by its own USB-C cable |
| Servo power supply | **Check the voltage on the servo labels first.** Likely 6–7.4 V (unverified). Allow about 5 A. A 6 V 5 A supply is the safe choice if the label allows it |
| 1000 µF capacitor, 16 V or more | Across the servo supply, close to the servos. Smooths the current spikes that can reset the ESP32 |
| Female-female jumper wires | 3 for signals and ground |
| A DC barrel jack adapter or terminal block | To split the supply out to both servos |
| USB-C **data** cable | Some cables are charge-only and won't flash the board |

## Wiring

```
 Servo supply +  ───────┬──────────── turn servo red (+)
                        ├──────────── tilt servo red (+)
                      [1000 µF]  (long leg / unmarked side to +, stripe to −)
 Servo supply −  ───────┴──────┬───── turn servo brown/black (−)
                               ├───── tilt servo brown/black (−)
                               └───── ESP32 GND        ← shared ground (important)

 ESP32 pin 18 (D18 / G18) ─────────── turn servo signal (orange/yellow)
 ESP32 pin 19 (D19 / G19) ─────────── tilt servo signal (orange/yellow)
 ESP32 USB-C ──────────────────────── USB charger (or the PC while flashing)
```

* **Never power the servos from the ESP32's 3V3 or 5V/VIN pins.** They draw far more than
  the board can supply and will brown it out or damage it.
* The ESP32's 3.3 V signal is enough for these servos (standard PWM).
* Every ground must be connected together: supply −, both servo −, ESP32 GND.
* When the ESP32 starts, both servos jump to center. Keep fingers and the phone clear the
  first time, and mount the horns so center is roughly straight ahead.

## Flashing the ESP32 (one time, on a computer that lets you install software)

1. Install **Arduino IDE 2** from https://www.arduino.cc/en/software
2. Open it. **File → Preferences**, in *Additional boards manager URLs* paste:
   `https://espressif.github.io/arduino-esp32/package_esp32_index.json` → OK.
3. **Tools → Board → Boards Manager**, search **esp32**, install
   **"esp32 by Espressif Systems"** (takes a few minutes).
4. Plug the ESP32 in with the USB-C data cable.
   * If no new COM port appears in **Tools → Port**, install the CP210x driver:
     https://www.silabs.com/developers/usb-to-uart-bridge-vcp-drivers → *Downloads* →
     *CP210x Windows Drivers*, unzip, right-click `silabser.inf` → Install. Unplug and replug.
5. **File → Open** → `orbit_neck/orbit_neck.ino` (keep it inside its `orbit_neck` folder).
6. **Tools → Board → esp32 → ESP32 Dev Module**, and **Tools → Port →** the new COM port.
7. Click **Upload** (→). If it sits on `Connecting.....`, hold the board's **BOOT** button
   * Tested 2026-10-30: some boards (e.g. CP2102 ones) never enter upload mode by themselves
     ("Wrong boot mode detected (0x13)"). Hold **BOOT** from clicking Upload until "Writing at…"
     appears, or: hold BOOT, tap EN, release BOOT, then Upload, and tap EN when it's done.
     "Hard resetting via RTS pin..." is the normal last line.
   * The neck won't appear in the phone's Bluetooth menu; that's normal (Orbit connects to it
     directly over Bluetooth LE, no pairing).
   until the percentage starts climbing.
8. Done when it says *Hard resetting via RTS pin*.

## Bench test (no phone yet)

1. With the servo supply on, open **Tools → Serial Monitor**, set **115200 baud** and
   **Newline**. Press the board's **EN** (reset) button: you should see
   `Orbit neck ready.`
2. Type `?` → it prints where both servos are.
3. Type `M 160 90` → the head turns a bit one way. `M 110 90` → the other way.
