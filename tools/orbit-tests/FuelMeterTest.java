package com.spacemod.flight;

public class FuelMeterTest {
    private static int tank;

    private static int drain(int requested) {
        int taken = Math.min(tank, requested);
        tank -= taken;
        return taken;
    }

    private static void check(double actual, double expected) {
        if (Math.abs(actual - expected) <= 1e-9) return;
        throw new AssertionError("expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        FuelMeter meter = new FuelMeter();
        check(meter.pay(10, 5, FuelMeterTest::drain), 0);
        tank = 2;
        check(meter.pay(10, 5, FuelMeterTest::drain), 4);
        check(meter.credit(), 0);
        // Refill after running dry. Two engines share the last mB at different efficiencies.
        tank = 1;
        check(meter.pay(1, 0.25, FuelMeterTest::drain), 1);
        check(tank, 0);
        check(meter.credit(), 0.75);
        check(meter.pay(3, 1.5, FuelMeterTest::drain), 1.5);
        check(meter.pay(3, 1.5, FuelMeterTest::drain), 0);
        tank = 10;
        double total = 0;
        for (int i = 0; i < 110; i++) total += meter.pay(1, 0.1, FuelMeterTest::drain);
        check(total, 100);
        check(tank, 0);
        check(meter.credit(), 0);
        System.out.println("all passed");
    }
}
