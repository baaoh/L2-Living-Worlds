/*
 * This file is part of the L2J Mobius project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.l2jmobius.gameserver.livingpop;

import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.groups.Party;

/**
 * Autopilot tuning (local fork): an autopilot character living as a bot picks its hunting zones, and the monsters it takes,
 * as if it were this many levels higher, while it is strong enough for it: in a party of enough members, and/or carrying
 * enough buffs (When). A real player with a party or full buffs outclasses the zones a bot of the same level is sent to;
 * alone and unbuffed it hunts for its own level again. Only autopilot rows (negative ids) are affected; the living bots keep
 * their own level. Set from the autopilot module (ZoneLevelBonus*, or .autopilot level N).
 */
public final class PilotTuning
{
	public static final int MAX_BONUS = 30;
	private static final int MAX_HUNT_LEVEL = 85;

	/** When the bonus applies. */
	public enum When
	{
		ALWAYS,
		PARTY,
		BUFFED,
		PARTY_OR_BUFFED,
		PARTY_AND_BUFFED
	}

	private static volatile int _levelBonus = 0;
	private static volatile When _when = When.PARTY_OR_BUFFED;
	private static volatile int _minParty = 3;
	private static volatile int _minBuffs = 15;

	private PilotTuning()
	{
	}

	/** @return the levels an autopilot adds to its own when the condition holds */
	public static int levelBonus()
	{
		return _levelBonus;
	}

	/** @param bonus the levels to add, 0 to {@link #MAX_BONUS} */
	public static void setLevelBonus(int bonus)
	{
		_levelBonus = Math.max(0, Math.min(MAX_BONUS, bonus));
	}

	/**
	 * @param when ALWAYS, PARTY, BUFFED, PARTY_OR_BUFFED or PARTY_AND_BUFFED (case and dashes ignored); unknown keeps the current
	 * @param minParty party members, the character included, that count as a party
	 * @param minBuffs buffs, dances and songs that count as buffed
	 */
	public static void setCondition(String when, int minParty, int minBuffs)
	{
		if (when != null)
		{
			try
			{
				_when = When.valueOf(when.trim().toUpperCase().replace('-', '_').replace(' ', '_'));
			}
			catch (IllegalArgumentException e)
			{
				// keeps the current one
			}
		}
		_minParty = Math.max(2, minParty);
		_minBuffs = Math.max(1, minBuffs);
	}

	/** @return the condition in plain words */
	public static String condition()
	{
		return switch (_when)
		{
			case ALWAYS -> "always";
			case PARTY -> "in a party of " + _minParty + "+";
			case BUFFED -> "with " + _minBuffs + "+ buffs";
			case PARTY_OR_BUFFED -> "in a party of " + _minParty + "+ or with " + _minBuffs + "+ buffs";
			case PARTY_AND_BUFFED -> "in a party of " + _minParty + "+ and with " + _minBuffs + "+ buffs";
		};
	}

	/** @return the character's party size (1 alone) */
	public static int partySize(Player player)
	{
		final Party party = player.getParty();
		return (party == null) ? 1 : party.getMembers().size();
	}

	/** @return the buffs, dances and songs on the character */
	public static int buffCount(Player player)
	{
		return player.getEffectList().getBuffCount() + player.getEffectList().getDanceCount();
	}

	/** @return whether the character is strong enough for the bonus now */
	public static boolean active(Player player)
	{
		if ((_levelBonus <= 0) || (player == null))
		{
			return false;
		}
		final boolean party = partySize(player) >= _minParty;
		final boolean buffed = buffCount(player) >= _minBuffs;
		return switch (_when)
		{
			case ALWAYS -> true;
			case PARTY -> party;
			case BUFFED -> buffed;
			case PARTY_OR_BUFFED -> party || buffed;
			case PARTY_AND_BUFFED -> party && buffed;
		};
	}

	/** @return whether this row is an autopilot character (its id is the negated object id) */
	public static boolean isPilot(long botId)
	{
		return botId < 0L;
	}

	/** @return the level a row hunts as: its own, plus the bonus for an autopilot strong enough for it */
	public static int huntLevel(ColdBot bot)
	{
		final int level = bot.getLevel();
		if (!isPilot(bot.getId()) || (_levelBonus <= 0))
		{
			return level;
		}
		return active(World.getInstance().getPlayer((int) bot.getCharId())) ? Math.min(MAX_HUNT_LEVEL, level + _levelBonus) : level;
	}

	/** @return the level a hot hunter with this living row id takes monsters as */
	public static int huntLevel(Player player, long botId)
	{
		return (isPilot(botId) && active(player)) ? Math.min(MAX_HUNT_LEVEL, player.getLevel() + _levelBonus) : player.getLevel();
	}
}
