import com.spacemod.planet.CubeGrid;
import com.spacemod.weather.Forecaster;
import com.spacemod.weather.WeatherSim;

/** A fixed 32x32-per-face planet. Compare all eight frames with the original simulation. */
public class WeatherForecastTest {
    private static final long[] BASELINE = {
        5500436641483L, 5499435140619L, 5501111679606L, 5498262437829L,
        6600311001558L, 6600642286440L, 5499821127765L, 5499029309159L
    };

    private static double[] sun(double hour) {
        double angle = hour * Math.PI / 12;
        return new double[]{Math.cos(angle), 0, Math.sin(angle)};
    }

    public static void main(String[] args) {
        CubeGrid grid = CubeGrid.of(32);
        var params = new WeatherSim.Params(1, 25, 5, 7, true);
        var terrain = new WeatherSim.Statics(new float[grid.cells], new float[grid.cells]);
        for (int k = 0; k < grid.cells; k++) {
            terrain.sea()[k] = grid.cx[k] > 0 ? 1 : 0;
            terrain.elevation()[k] = (float) Math.max(0, 90 * grid.cz[k]);
        }
        var live = WeatherSim.initial(grid, terrain, sun(0), params, 1234L);
        long original = live.hash();
        var forecast = Forecaster.make(grid, terrain, live, params, WeatherForecastTest::sun);
        if (live.hash() != original || live.seed != 1234L) throw new AssertionError("live state changed");
        if (forecast.frames().size() != BASELINE.length) throw new AssertionError("missing forecast frame");
        for (int i = 0; i < BASELINE.length; i++) {
            var frame = forecast.frames().get(i);
            if (frame.state().hash() != BASELINE[i])
                throw new AssertionError("weather changed at +" + frame.lead() + "h");
        }
        System.out.printf("All 8 forecast frames matched in %.0f ms%n", forecast.makeMs());
    }
}
