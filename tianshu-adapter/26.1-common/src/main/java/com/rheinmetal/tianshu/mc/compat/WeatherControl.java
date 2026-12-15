package com.rheinmetal.tianshu.mc.compat;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.WeatherData;

import java.util.Objects;

/**
 * The world's weather, which 26.x moved out of the level's stored data into its own saved datum.
 *
 * <p>The question the adapter asks did not change — is it raining, is it thundering, make it clear/rain/thunder — but
 * the answer moved. {@code LevelData} no longer carries the three timers or the two flags; {@link WeatherData} does,
 * and a server level hands it over with {@code getWeatherData()}. Reading the stored datum rather than the level's
 * ramped rain level is deliberate and was already the adapter's rule: a level fades its rain in over about a second,
 * and a caller deciding whether to go outside needs to be told what the weather <em>is</em>, not how far the fade has
 * come.</p>
 *
 * <p>{@link #set} takes the same four numbers the old {@code setWeatherParameters} took, in the same order, because
 * every caller of that method — the server action and the acceptance bench — thinks in those terms. The split across
 * fields is this class's only job: the old call's single weather timer is the rain timer and the thunder timer at
 * once, which is what makes "rain for 12000 ticks" also mean "no thunder for 12000 ticks".</p>
 */
public final class WeatherControl {

    /** What the stored weather currently is, as the adapter's own vocabulary. */
    public static String weather(ServerLevel level) {
        WeatherData weather = level.getWeatherData();
        if (weather.isThundering()) {
            return "thunder";
        }
        return weather.isRaining() ? "rain" : "clear";
    }

    /**
     * Applies one weather change.
     *
     * @param clearTime      ticks the weather stays clear before it may change on its own
     * @param weatherTime    ticks the weather stays as set before it may change on its own
     * @param raining        whether it rains
     * @param thundering     whether it thunders (a level can thunder while it rains, but not without rain)
     */
    public static void set(ServerLevel level, int clearTime, int weatherTime, boolean raining, boolean thundering) {
        Objects.requireNonNull(level, "level");
        WeatherData weather = level.getWeatherData();
        weather.setClearWeatherTime(clearTime);
        weather.setRainTime(weatherTime);
        weather.setThunderTime(weatherTime);
        weather.setRaining(raining);
        weather.setThundering(thundering);
    }

    private WeatherControl() {
    }
}
