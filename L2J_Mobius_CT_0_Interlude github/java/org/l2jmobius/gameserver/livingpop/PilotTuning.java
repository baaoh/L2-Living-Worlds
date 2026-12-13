/*
 * This file is part of the L2J Mobius project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.l2jmobius.gameserver.livingpop;

/**
 * Autopilot tuning (local fork): an autopilot character living as a bot picks its hunting zones, and the monsters it takes,
 * as if it were this many levels higher. A real player with a strong party or gear outclasses the zones a bot of the same
 * level is sent to. Only autopilot rows (negative ids) are affected; the living bots keep their own level. Set from the
 * autopilot module (ZoneLevelBonus, or .autopilot level N).
 */
public final class PilotTuning
{
	public static final int MAX_BONUS = 30;
	private static final int MAX_HUNT_LEVEL = 85;

	private static volatile int _levelBonus = 0;

	private PilotTuning()
	{
	}

	/** @return the levels an autopilot adds to its own when it chooses zones and monsters */
	public static int levelBonus()
	{
		return _levelBonus;
	}

	/** @param bonus the levels to add, 0 to {@link #MAX_BONUS} */
	public static void setLevelBonus(int bonus)
	{
		_levelBonus = Math.max(0, Math.min(MAX_BONUS, bonus));
	}

	/** @return whether this row is an autopilot character (its id is the negated object id) */
	public static boolean isPilot(long botId)
	{
		return botId < 0L;
	}

	/** @return the level a row hunts as: its own, plus the bonus for an autopilot */
	public static int huntLevel(ColdBot bot)
	{
		final int level = bot.getLevel();
		return (isPilot(bot.getId()) && (_levelBonus > 0)) ? Math.min(MAX_HUNT_LEVEL, level + _levelBonus) : level;
	}

	/** @return the level a hot hunter with this living row id takes monsters as */
	public static int huntLevel(int level, long botId)
	{
		return (isPilot(botId) && (_levelBonus > 0)) ? Math.min(MAX_HUNT_LEVEL, level + _levelBonus) : level;
	}
}
