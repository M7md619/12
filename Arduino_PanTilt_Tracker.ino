#include <Stepper.h>
#include <Servo.h>

const int stepsPerRevolution = 200;
Stepper panStepper(stepsPerRevolution, 8, 9, 10, 11);

Servo tiltServo;
const int servoPin = 6;

int tiltAngle = 90;
const int trackStepPan = 2;
const int trackStepTilt = 2;

void setup() {
  Serial.begin(115200);
  panStepper.setSpeed(30);
  
  tiltServo.attach(servoPin);
  tiltServo.write(tiltAngle);
}

void loop() {
  if (Serial.available() > 0) {
    char cmd = Serial.read();

    if (cmd == 'R') {
      panStepper.step(trackStepPan);
    } 
    else if (cmd == 'L') {
      panStepper.step(-trackStepPan);
    } 
    else if (cmd == 'U') {
      tiltAngle = constrain(tiltAngle + trackStepTilt, 30, 150);
      tiltServo.write(tiltAngle);
    } 
    else if (cmd == 'D') {
      tiltAngle = constrain(tiltAngle - trackStepTilt, 30, 150);
      tiltServo.write(tiltAngle);
    }
    else if (cmd == 'C') {
      tiltAngle = 90;
      tiltServo.write(tiltAngle);
    }
  }
}
