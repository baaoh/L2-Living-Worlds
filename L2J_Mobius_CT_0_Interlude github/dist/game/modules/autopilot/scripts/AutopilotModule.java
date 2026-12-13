package modules.autopilot;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.livingpop.PilotTuning;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Creature;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.Summon;
import org.l2jmobius.gameserver.model.events.EventType;
import org.l2jmobius.gameserver.model.events.holders.actor.creature.OnCreatureAttack;
import org.l2jmobius.gameserver.model.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.model.events.holders.actor.creature.OnCreatureSkillUse;
import org.l2jmobius.gameserver.model.events.holders.actor.creature.OnCreatureTeleported;
import org.l2jmobius.gameserver.model.events.holders.actor.player.OnPlayerLogout;
import org.l2jmobius.gameserver.model.events.holders.actor.player.OnPlayerMoveRequest;
import org.l2jmobius.gameserver.modules.GameModule;
import org.l2jmobius.gameserver.modules.ModuleContext;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;

/**
 * Testing tools for the bots.
 * <ul>
 * <li>{@code .autopilot}: your own character lives as a hot Living Population bot (the same life step and hunter logic the
 * hot living bots run): it hunts, leaves a zone it has outgrown, goes to town, shops, trains and changes class. It spends
 * and changes the character like a bot, so use a test character. {@code .autopilot spot} only hunts around where you
 * stand (the plain field hunter). Clicking to move, the command again, or logging out hands control back.</li>
 * <li>{@code .follow <name>}: you follow a real living bot, hidden and unhurt, so it stays live and you see what it does.
 * {@code .follow} alone or a click to move stops it.</li>
 * </ul>
 */
public class AutopilotModule implements GameModule
{
	private static final double WATCH_FOLLOW_RANGE = 200;
	private static final double WATCH_JUMP_RANGE = 2500;
	private static final double WATCH_WAKE_RANGE = 1000;

	/** A watcher's target and the hide/invulnerable state it had before. */
	private static final class Watch
	{
		final String name;
		final boolean invisible;
		final boolean invul;

		Watch(String name, Player watcher)
		{
			this.name = name;
			invisible = watcher.isInvisible();
			invul = watcher.isInvul();
		}
	}

	private final Map<Integer, Boolean> _shown = new ConcurrentHashMap<>();
	private final Map<Integer, Watch> _watches = new ConcurrentHashMap<>();
	private final Map<Integer, Gauge> _gauges = new ConcurrentHashMap<>();
	private AutoParams _auto;
	private boolean _autoMode;
	private String _fixedWhen;
	private int _fixedBonus;

	@Override
	public void onEnable(ModuleContext context)
	{
		if (!context.config().getBoolean("Enabled", false))
		{
			return;
		}
		final boolean gmOnly = context.config().getBoolean("GmOnly", true);
		final boolean showStatus = context.config().getBoolean("ShowStatus", true);
		PilotTuning.setLevelBonus(context.config().getInt("ZoneLevelBonus", 0));
		PilotTuning.setCondition(context.config().getString("ZoneLevelBonusWhen", "PartyOrBuffed"), context.config().getInt("ZoneLevelBonusMinParty", 3), context.config().getInt("ZoneLevelBonusMinBuffs", 15));
		_fixedWhen = context.config().getString("ZoneLevelBonusWhen", "PartyOrBuffed");
		_fixedBonus = PilotTuning.levelBonus();
		_auto = new AutoParams(context.config().getInt("AutoStartBonus", 0), Math.max(1, context.config().getInt("AutoStep", 2)), Math.max(5, context.config().getInt("AutoEvalKills", 20)), context.config().getInt("AutoFastKillSeconds", 12), context.config().getInt("AutoSlowKillSeconds", 35), context.config().getInt("AutoEasyHpLossPercent", 20) / 100.0, context.config().getInt("AutoHardHpLossPercent", 50) / 100.0, context.config().getInt("AutoKeepExpPercent", 85) / 100.0, context.config().getInt("AutoHoldMinutes", 30) * 60000L);
		if (context.config().getString("ZoneLevelBonusMode", "Auto").trim().equalsIgnoreCase("auto"))
		{
			setAuto(true);
		}
		Gauge.log = message -> context.logging().info(message);
		// Auto level: what the autopilot's group does in fights, kills and deaths.
		context.events().<OnCreatureAttack> onPlayers(EventType.ON_CREATURE_ATTACK, e -> engaged(e.getAttacker(), e.getTarget()));
		context.events().<OnCreatureSkillUse> onPlayers(EventType.ON_CREATURE_SKILL_USE, e -> engaged(e.getCaster(), e.getTarget()));
		context.events().<OnCreatureDeath> onMonsters(EventType.ON_CREATURE_DEATH, e -> killed(e.getTarget()));
		context.events().<OnCreatureDeath> onPlayers(EventType.ON_CREATURE_DEATH, e -> died(e.getTarget()));
		ThreadPool.scheduleAtFixedRate(() -> tick(showStatus), 1000, 1000);
		context.handlers().registerVoicedCommand(new IVoicedCommandHandler()
		{
			@Override
			public boolean onCommand(String command, Player player, String params)
			{
				if (gmOnly && !player.isGM())
				{
					player.sendMessage("Autopilot: GM only (GmOnly = True in config/module.ini).");
					return true;
				}
				if ("follow".equals(command))
				{
					watch(player, (params == null) ? "" : params.trim());
				}
				else if ((params != null) && params.trim().toLowerCase().startsWith("level"))
				{
					level(player, params.trim().substring(5).trim());
				}
				else
				{
					autopilot(player, (params != null) && params.trim().equalsIgnoreCase("spot"));
				}
				return true;
			}

			@Override
			public String[] getCommandList()
			{
				return new String[]
				{
					"autopilot",
					"follow"
				};
			}
		});
		// The client sends a move request only for your own click; the bots move you server side.
		context.events().<OnPlayerMoveRequest> onGlobal(EventType.ON_PLAYER_MOVE_REQUEST, e ->
		{
			stop(e.getPlayer(), "Autopilot off: you took control.");
			unwatch(e.getPlayer(), "Follow off: you moved.");
		});
		context.events().<OnCreatureTeleported> onGlobal(EventType.ON_CREATURE_TELEPORTED, e ->
		{
			// A living bot teleports on its own (gatekeeper, Scroll of Escape, back to town after dying): only a spot autopilot stops.
			if (e.getCreature().isPlayer() && (LivingPopulationManager.getInstance().pilotStatus(e.getCreature().asPlayer()) == null))
			{
				stop(e.getCreature().asPlayer(), "Autopilot off: you teleported.");
			}
		});
		context.events().<OnPlayerLogout> onGlobal(EventType.ON_PLAYER_LOGOUT, e ->
		{
			stop(e.getPlayer(), null);
			unwatch(e.getPlayer(), null);
		});
		context.logging().info("Autopilot enabled: .autopilot, .follow" + (gmOnly ? " (GM only)." : "."));
	}

	/** .autopilot level [auto|N]: shows the level bonus, switches to auto, or sets a fixed bonus (until restart; module.ini keeps it). */
	private void level(Player player, String value)
	{
		if (value.equalsIgnoreCase("auto"))
		{
			setAuto(true);
		}
		else if (!value.isEmpty())
		{
			try
			{
				_fixedBonus = Integer.parseInt(value);
			}
			catch (NumberFormatException e)
			{
				player.sendMessage("Usage: .autopilot level [auto | 0-" + PilotTuning.MAX_BONUS + "]");
				return;
			}
			setAuto(false);
		}
		final int bonus = PilotTuning.levelBonus();
		if (_autoMode)
		{
			player.sendMessage("Auto level: now hunts as if " + bonus + " levels higher (level " + Math.min(85, player.getLevel() + bonus) + "). It raises this while kills are quick and the party barely gets hurt, and lowers it on deaths, slow kills or heavy damage.");
			final Gauge gauge = _gauges.get(player.getObjectId());
			player.sendMessage((gauge == null) ? "No fights measured yet: start .autopilot." : gauge.report());
		}
		else if (bonus == 0)
		{
			player.sendMessage("Autopilot hunts zones and monsters for your own level.");
		}
		else
		{
			final boolean on = PilotTuning.active(player);
			player.sendMessage("Fixed level: hunts as if " + bonus + " levels higher " + PilotTuning.condition() + ".");
			player.sendMessage("Now: party of " + PilotTuning.partySize(player) + ", " + PilotTuning.buffCount(player) + " buffs, so " + (on ? ("ON (hunts as level " + Math.min(85, player.getLevel() + bonus) + ")") : "OFF (hunts for your own level)") + ".");
		}
		if (!value.isEmpty())
		{
			player.sendMessage("It applies at its next zone decision. ZoneLevelBonusMode and ZoneLevelBonus in config/module.ini keep it after a restart.");
		}
	}

	private void setAuto(boolean on)
	{
		_autoMode = on;
		if (on)
		{
			// Auto measures the strength itself: the bonus holds whatever the party or buffs.
			PilotTuning.setCondition("Always", 3, 15);
			PilotTuning.setLevelBonus(_auto.start());
			_gauges.values().forEach(Gauge::restart);
		}
		else
		{
			PilotTuning.setCondition(_fixedWhen, 3, 15);
			PilotTuning.setLevelBonus(_fixedBonus);
		}
	}

	/** @return the autopilot whose group this creature (a player or its summon) belongs to, if it is gauged */
	private Gauge gaugeOf(Creature creature)
	{
		if ((creature == null) || _gauges.isEmpty())
		{
			return null;
		}
		final Player player = creature.isPlayer() ? creature.asPlayer() : ((creature instanceof Summon) ? ((Summon) creature).getOwner() : null);
		if (player == null)
		{
			return null;
		}
		for (Gauge gauge : _gauges.values())
		{
			final Player pilot = World.getInstance().getPlayer(gauge.objectId);
			if ((pilot != null) && ((pilot == player) || pilot.isInPartyWith(player)))
			{
				return gauge;
			}
		}
		return null;
	}

	private void engaged(Creature attacker, Creature target)
	{
		if (_autoMode && (target != null) && target.isMonster())
		{
			final Gauge gauge = gaugeOf(attacker);
			if (gauge != null)
			{
				gauge.engaged(target.getObjectId());
			}
		}
	}

	private void killed(Creature monster)
	{
		if (!_autoMode || (monster == null))
		{
			return;
		}
		for (Gauge gauge : _gauges.values())
		{
			if (gauge.killed(monster.getObjectId()))
			{
				gauge.decide(World.getInstance().getPlayer(gauge.objectId), _auto, false);
				return;
			}
		}
	}

	private void died(Creature dead)
	{
		final Gauge gauge = _autoMode ? gaugeOf(dead) : null;
		if (gauge != null)
		{
			gauge.decide(World.getInstance().getPlayer(gauge.objectId), _auto, true);
		}
	}

	/** Auto level tuning (module.ini Auto*). */
	private static final class AutoParams
	{
		private final int _start;
		private final int _step;
		private final int _evalKills;
		private final int _fastKillSeconds;
		private final int _slowKillSeconds;
		private final double _easyLoss;
		private final double _hardLoss;
		private final double _keepExp;
		private final long _holdMs;

		AutoParams(int start, int step, int evalKills, int fastKillSeconds, int slowKillSeconds, double easyLoss, double hardLoss, double keepExp, long holdMs)
		{
			_start = start;
			_step = step;
			_evalKills = evalKills;
			_fastKillSeconds = fastKillSeconds;
			_slowKillSeconds = slowKillSeconds;
			_easyLoss = easyLoss;
			_hardLoss = hardLoss;
			_keepExp = keepExp;
			_holdMs = holdMs;
		}

		int start()
		{
			return _start;
		}

		int step()
		{
			return _step;
		}

		int evalKills()
		{
			return _evalKills;
		}

		int fastKillSeconds()
		{
			return _fastKillSeconds;
		}

		int slowKillSeconds()
		{
			return _slowKillSeconds;
		}

		double easyLoss()
		{
			return _easyLoss;
		}

		double hardLoss()
		{
			return _hardLoss;
		}

		double keepExp()
		{
			return _keepExp;
		}

		long holdMs()
		{
			return _holdMs;
		}
	}

	/**
	 * Auto level: measures how the autopilot's group fares (seconds a kill takes from the first hit, the share of HP the
	 * party is missing while it fights, deaths, experience an hour from the first kill on, soulshots used) and moves the
	 * level bonus: up a step while it is too easy, down on a death, slow kills or heavy damage, and back down when a step up
	 * earned less experience an hour than the level before (that level is then the ceiling for a while).
	 */
	private static final class Gauge
	{
		/** Every decision goes to the server log (game/log/java0.log, "module.autopilot"). */
		static volatile java.util.function.Consumer<String> log;

		final int objectId;
		private final Map<Integer, Long> _fights = new ConcurrentHashMap<>();
		private int _kills;
		private double _killSeconds;
		private double _lossSum;
		private int _lossSamples;
		private long _firstKillAt;
		private long _lastKillAt;
		private long _expAtFirstKill;
		private long _expNow;
		private long _shots;
		private final Map<Integer, Long> _shotStock = new ConcurrentHashMap<>();
		private double _lastExpHour = -1; // the level before a step up earned this
		private boolean _steppedUp;
		private int _ceiling = PilotTuning.MAX_BONUS;
		private long _ceilingUntil;
		private String _last = "no decision yet";

		Gauge(int objectId)
		{
			this.objectId = objectId;
		}

		synchronized void restart()
		{
			_fights.clear();
			_kills = 0;
			_killSeconds = 0;
			_lossSum = 0;
			_lossSamples = 0;
			_firstKillAt = 0;
			_lastKillAt = 0;
			_shots = 0;
		}

		void engaged(int monsterId)
		{
			_fights.putIfAbsent(monsterId, System.currentTimeMillis());
			if (_fights.size() > 200)
			{
				_fights.clear(); // stale entries from monsters that left or reset
			}
		}

		synchronized boolean killed(int monsterId)
		{
			final Long since = _fights.remove(monsterId);
			if (since == null)
			{
				return false;
			}
			final long now = System.currentTimeMillis();
			if (_kills == 0)
			{
				_firstKillAt = now;
				_expAtFirstKill = _expNow;
			}
			else
			{
				_killSeconds += Math.min(120, (now - since) / 1000.0); // the first kill only starts the clock (travel time is not hunting)
			}
			_kills++;
			_lastKillAt = now;
			return true;
		}

		/** Each second: the party's missing HP while fighting, experience and soulshots. */
		synchronized void sample(Player pilot)
		{
			_expNow = pilot.getExp();
			for (Integer shot : pilot.getAutoSoulShot())
			{
				final long count = pilot.getInventory().getInventoryItemCount(shot, -1);
				final Long before = _shotStock.put(shot, count);
				if ((before != null) && (count < before))
				{
					_shots += before - count;
				}
			}
			final long now = System.currentTimeMillis();
			_fights.values().removeIf(since -> (now - since) > 120000L); // taken by someone else, or it reset: not a fight any more
			if (_fights.isEmpty())
			{
				return; // resting, looting or travelling: not counted as fight damage
			}
			double missing = 0;
			int members = 0;
			for (Player member : (pilot.getParty() == null) ? java.util.List.of(pilot) : pilot.getParty().getMembers())
			{
				if ((member.getMaxHp() > 0) && (member == pilot || member.calculateDistance2D(pilot) < 2000))
				{
					missing += member.isDead() ? 1.0 : (1.0 - (member.getCurrentHp() / member.getMaxHp()));
					members++;
				}
			}
			if (members > 0)
			{
				_lossSum += missing / members;
				_lossSamples++;
			}
		}

		private double killSeconds()
		{
			return (_kills > 1) ? (_killSeconds / (_kills - 1)) : 0;
		}

		private double loss()
		{
			return (_lossSamples == 0) ? 0 : (_lossSum / _lossSamples);
		}

		private double expHour()
		{
			final long span = _lastKillAt - _firstKillAt;
			return (span < 60000) ? 0 : ((_expNow - _expAtFirstKill) * 3600000.0 / span);
		}

		synchronized String report()
		{
			final double expHour = expHour();
			return "Last " + _kills + " kills: " + String.format("%.1f", killSeconds()) + " s a kill, party missing " + Math.round(loss() * 100) + "% HP in fights, " + ((expHour > 0) ? (String.format("%,d", Math.round(expHour)) + " exp/h") : "exp/h not measured yet") + ((_shots > 0) ? (", " + _shots + " shots (" + String.format("%,d", (_expNow - _expAtFirstKill) / Math.max(1, _shots)) + " exp a shot)") : "") + ". Last change: " + _last + ".";
		}

		/** After a kill or a death in the group: moves the bonus when the measure says so. */
		synchronized void decide(Player pilot, AutoParams params, boolean death)
		{
			if (pilot == null)
			{
				return;
			}
			final int bonus = PilotTuning.levelBonus();
			final long now = System.currentTimeMillis();
			if (death)
			{
				move(pilot, bonus - params.step(), "a death in the party");
				hold(bonus - params.step(), now, params);
				return;
			}
			if (_kills < 3)
			{
				return;
			}
			final double seconds = killSeconds();
			final double loss = loss();
			// Danger reads early (every kill from the 3rd); easy and the experience check wait for the full count.
			if ((loss >= params.hardLoss()) || (seconds >= params.slowKillSeconds()))
			{
				move(pilot, bonus - params.step(), (loss >= params.hardLoss()) ? ("the party missed " + Math.round(loss * 100) + "% HP in fights") : ("kills took " + Math.round(seconds) + " s"));
				_steppedUp = false;
				return;
			}
			if (_kills < params.evalKills())
			{
				return;
			}
			final double expHour = expHour();
			if (_steppedUp && (_lastExpHour > 0) && (expHour > 0) && (expHour < (_lastExpHour * params.keepExp())))
			{
				move(pilot, bonus - params.step(), String.format("%,d", Math.round(expHour)) + " exp/h, less than the " + String.format("%,d", Math.round(_lastExpHour)) + " before the step up");
				hold(bonus - params.step(), now, params);
				_steppedUp = false;
				return;
			}
			final int ceiling = (now < _ceilingUntil) ? _ceiling : PilotTuning.MAX_BONUS;
			if ((seconds <= params.fastKillSeconds()) && (loss <= params.easyLoss()) && ((bonus + params.step()) <= ceiling))
			{
				_lastExpHour = expHour;
				_steppedUp = true;
				move(pilot, bonus + params.step(), "kills took " + String.format("%.1f", seconds) + " s and the party missed " + Math.round(loss * 100) + "% HP");
				return;
			}
			_steppedUp = false;
			_last = "held at +" + bonus + " (" + Math.round(seconds) + " s a kill, " + Math.round(loss * 100) + "% HP missing)";
			note(pilot, "Auto level " + _last + ", " + String.format("%,d", Math.round(expHour)) + " exp/h");
			restart(); // a new window at the same level
		}

		private static void note(Player pilot, String text)
		{
			final java.util.function.Consumer<String> out = log;
			if (out != null)
			{
				out.accept(pilot.getName() + " (level " + pilot.getLevel() + "): " + text);
			}
		}

		private void hold(int level, long now, AutoParams params)
		{
			_ceiling = Math.max(0, level);
			_ceilingUntil = now + params.holdMs();
		}

		private void move(Player pilot, int to, String why)
		{
			final int from = PilotTuning.levelBonus();
			PilotTuning.setLevelBonus(to);
			final int now = PilotTuning.levelBonus();
			restart();
			if (now == from)
			{
				_last = "stays at +" + now + " (" + why + ")";
				note(pilot, "Auto level " + _last);
				return;
			}
			_last = "+" + from + " to +" + now + " (" + why + ")";
			note(pilot, "Auto level " + _last);
			pilot.sendMessage("Auto level: hunts as if " + now + " levels higher (" + (now > from ? "harder" : "easier") + " zones): " + why + ".");
		}
	}

	private void autopilot(Player player, boolean spot)
	{
		final PhantomManager manager = PhantomManager.getInstance();
		if (manager.stopAutopilot(player))
		{
			player.sendMessage("Autopilot off.");
			return;
		}
		if (_watches.containsKey(player.getObjectId()))
		{
			player.sendMessage("Stop following first (.follow).");
			return;
		}
		if (!manager.startAutopilot(player))
		{
			player.sendMessage("Autopilot cannot start right now (dead, Olympiad, private store, or already driven by the bots).");
			return;
		}
		_shown.put(player.getObjectId(), Boolean.TRUE);
		final String refused = spot ? "" : LivingPopulationManager.getInstance().pilot(player);
		if (refused == null)
		{
			player.sendMessage("Autopilot on as a living bot: it hunts, changes zones, goes to town, shops, trains and changes class like the living bots.");
			player.sendMessage("It spends your adena, sells loot and swaps gear like a bot. Use a test character. Click to move or type .autopilot to take back control.");
		}
		else
		{
			player.sendMessage("Autopilot on: the bot logic hunts around this spot" + (spot ? "" : (" (not as a living bot: " + refused + ")")) + ". Click to move or type .autopilot to take back control.");
		}
	}

	private void watch(Player player, String name)
	{
		if (unwatch(player, "Follow off."))
		{
			return;
		}
		if (name.isEmpty())
		{
			player.sendMessage("Usage: .follow <living bot name>. Type .follow again to stop.");
			return;
		}
		if (PhantomManager.getInstance().isAutopilot(player))
		{
			player.sendMessage("Turn autopilot off first (.autopilot).");
			return;
		}
		final LivingPopulationManager.Watched bot = LivingPopulationManager.getInstance().watched(name);
		if (bot == null)
		{
			player.sendMessage("No living bot is named " + name + ".");
			return;
		}
		_watches.put(player.getObjectId(), new Watch(bot.name(), player));
		player.setInvisible(true);
		player.setInvul(true);
		player.broadcastUserInfo();
		player.setRunning();
		player.sendMessage("Following " + bot.name() + ": you are hidden and cannot be hurt. Type .follow or click to move to stop.");
	}

	/** @return whether the player was watching */
	private boolean unwatch(Player player, String message)
	{
		final Watch watch = (player == null) ? null : _watches.remove(player.getObjectId());
		if (watch == null)
		{
			return false;
		}
		player.setInvisible(watch.invisible);
		player.setInvul(watch.invul);
		player.broadcastUserInfo();
		if (!player.isDead())
		{
			player.getAI().setIntention(Intention.IDLE);
		}
		if (message != null)
		{
			player.sendMessage(message);
		}
		return true;
	}

	private void tick(boolean showStatus)
	{
		if (_autoMode)
		{
			for (Player player : World.getInstance().getPlayers())
			{
				if (PhantomManager.getInstance().isAutopilot(player) && (LivingPopulationManager.getInstance().pilotStatus(player) != null))
				{
					_gauges.computeIfAbsent(player.getObjectId(), Gauge::new).sample(player);
				}
				else
				{
					_gauges.remove(player.getObjectId());
				}
			}
			_gauges.keySet().removeIf(id -> World.getInstance().getPlayer(id) == null);
		}
		for (Integer id : _shown.keySet())
		{
			final Player player = World.getInstance().getPlayer(id);
			final String status = (player == null) ? null : PhantomManager.getInstance().autopilotStatus(player);
			if (status == null)
			{
				_shown.remove(id); // stopped (any reason) or logged out
				continue;
			}
			if (showStatus)
			{
				final int bonus = PilotTuning.active(player) ? PilotTuning.levelBonus() : 0;
				player.sendPacket(new ExShowScreenMessage((bonus > 0) ? (status + "  |  zones +" + bonus + " lv") : status, ExShowScreenMessage.TOP_CENTER, 1500));
			}
		}
		for (Map.Entry<Integer, Watch> entry : _watches.entrySet())
		{
			final Player watcher = World.getInstance().getPlayer(entry.getKey());
			if (watcher == null)
			{
				_watches.remove(entry.getKey());
				continue;
			}
			if (watcher.isDead())
			{
				unwatch(watcher, "Follow off: you died.");
				continue;
			}
			if (watcher.isTeleporting())
			{
				continue; // still loading in from the last jump
			}
			try
			{
				follow(watcher, entry.getValue(), showStatus);
			}
			catch (RuntimeException e)
			{
				unwatch(watcher, "Follow off: " + e.getMessage());
			}
		}
	}

	/** Keeps the watcher beside its bot: walks after it, jumps when it teleported, and waits at its row while it is cold. */
	private void follow(Player watcher, Watch watch, boolean showStatus)
	{
		final LivingPopulationManager.Watched bot = LivingPopulationManager.getInstance().watched(watch.name);
		if (bot == null)
		{
			unwatch(watcher, "Follow off: " + watch.name + " is gone.");
			return;
		}
		final Player live = World.getInstance().getPlayer(bot.name());
		final boolean hot = (live != null) && PhantomManager.getInstance().isLivingPopulation(live);
		if (hot)
		{
			final double distance = watcher.calculateDistance2D(live);
			if (distance > WATCH_JUMP_RANGE)
			{
				watcher.teleToLocation(live.getX(), live.getY(), live.getZ());
			}
			else if ((distance > WATCH_FOLLOW_RANGE) && (watcher.getAI().getIntention() != Intention.FOLLOW))
			{
				watcher.setRunning();
				watcher.getAI().setIntention(Intention.FOLLOW, live);
			}
		}
		else if (Math.hypot(watcher.getX() - bot.x(), watcher.getY() - bot.y()) > WATCH_WAKE_RANGE)
		{
			watcher.teleToLocation(bot.x(), bot.y(), bot.z()); // stand by its row so it goes live
		}
		if (showStatus)
		{
			final String line = "Following " + bot.name() + " (level " + (hot ? live.getLevel() : bot.level()) + "): " + bot.doing() + (hot ? "" : "  |  cold, waiting for it to go live");
			watcher.sendPacket(new ExShowScreenMessage(line, ExShowScreenMessage.TOP_CENTER, 1500));
		}
	}

	private static void stop(Player player, String message)
	{
		if (PhantomManager.getInstance().stopAutopilot(player) && (message != null))
		{
			player.sendMessage(message);
		}
	}
}
