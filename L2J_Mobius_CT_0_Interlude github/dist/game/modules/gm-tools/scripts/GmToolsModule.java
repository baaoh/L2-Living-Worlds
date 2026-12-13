package modules.gmtools;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.data.xml.SkillTreeData;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;
import org.l2jmobius.gameserver.handler.IParseBoardHandler;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.WorldObject;
import org.l2jmobius.gameserver.model.actor.Creature;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.Summon;
import org.l2jmobius.gameserver.model.skill.Skill;
import org.l2jmobius.gameserver.model.skill.holders.SkillLearn;
import org.l2jmobius.gameserver.model.spawns.Spawn;
import org.l2jmobius.gameserver.model.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.modules.GameModule;
import org.l2jmobius.gameserver.modules.ModuleContext;

/**
 * GM helpers. .fullbuff [party|target|fighter|mage], .heal, .cleanse, .mana [party|target|off] (all take party|target).
 * Mana Flow is a real buff: skill 7060 (the GM "Master's Blessing - Clarity", redefined in stats/skills/07000-07099.xml
 * with its own slot). While a character (or its pet) carries it, it regains a share of its max MP every second. Being a
 * normal buff it shows an icon, is saved on logout, and ends with its timer, a cleanse or death.
 */
public class GmToolsModule implements GameModule
{
	@Override
	public void onEnable(ModuleContext context)
	{
		if (!context.config().getBoolean("Enabled", false))
		{
			return;
		}
		final Settings s = new Settings();
		s.gmOnly = context.config().getBoolean("GmOnly", true);
		s.fighter = context.config().getString("FighterBuffs", "1068,1040,1045,1086,1077,1242,1240,1204");
		s.mage = context.config().getString("MageBuffs", "1085,1059,1078,1040,1045,1048,1204");
		s.buffSummon = context.config().getBoolean("BuffSummon", true);
		s.duration = context.config().getInt("BuffDurationSeconds", 0);
		s.manaWithFullbuff = context.config().getBoolean("ManaFlowWithFullbuff", true);
		s.manaPercent = Math.max(1, context.config().getInt("ManaFlowPercentPerSecond", 100));
		s.manaSeconds = context.config().getInt("ManaFlowDurationSeconds", 18000);

		// Local fork: ordinary monsters respawn faster (or slower); raid bosses and their minions keep their timers.
		Spawn.setMonsterRespawnMultiplier(context.config().getDouble("MonsterRespawnMultiplier", 1.0));
		context.logging().info("Monster respawn delay x" + Spawn.getMonsterRespawnMultiplier());
		final Commands commands = new Commands(s);
		context.handlers().registerVoicedCommand(commands);
		final Learner learner = new Learner(context.config().getBoolean("LearnGmOnly", false), context.config().getBoolean("LearnCostsSp", true), context.config().getBoolean("LearnNeedsBooks", false));
		context.handlers().registerVoicedCommand(learner);
		ThreadPool.scheduleAtFixedRate(commands::manaTick, 1000, 1000);
		// Alt+B buffer page buttons: bypass _bbsgmtools;fullbuff[;party|target] and _bbsgmtools;mana[;...], then the page again.
		context.handlers().registerBoard(new IParseBoardHandler()
		{
			@Override
			public boolean onCommand(String command, Player player)
			{
				final String[] parts = command.split(";");
				final String what = (parts.length > 1) ? parts[1].trim() : "fullbuff";
				if (what.equals("fullbuff") || what.equals("mana") || what.equals("heal") || what.equals("cleanse"))
				{
					commands.onCommand(what, player, (parts.length > 2) ? parts[2].trim() : "");
				}
				else if (what.equals("learn"))
				{
					learner.onCommand("learn", player, "");
				}
				CommunityBoardHandler.getInstance().handleParseCommand("_bbstop;" + ((parts.length > 3) ? parts[3].trim() : "buffer/main.html"), player);
				return true;
			}

			@Override
			public String[] getCommandList()
			{
				return new String[]
				{
					"_bbsgmtools"
				};
			}
		});
		context.logging().info("GM Tools module enabled: .fullbuff .heal .cleanse .mana (GmOnly=" + s.gmOnly + "), .learn");
	}

	/**
	 * .learn (and the Alt+B button): learns every class skill available at the character's level, as the trainer would,
	 * repeating until nothing more can be learned. It spends SP like the trainer (LearnCostsSp) and skips skills that need a
	 * spellbook or other item unless LearnNeedsBooks = False lets them be learned without it.
	 */
	private static class Learner implements IVoicedCommandHandler
	{
		private final boolean _gmOnly;
		private final boolean _costsSp;
		private final boolean _needsBooks;

		Learner(boolean gmOnly, boolean costsSp, boolean needsBooks)
		{
			_gmOnly = gmOnly;
			_costsSp = costsSp;
			_needsBooks = needsBooks;
		}

		@Override
		public boolean onCommand(String command, Player player, String params)
		{
			if (player == null)
			{
				return false;
			}
			if (_gmOnly && !player.isGM())
			{
				player.sendMessage("Only GMs can use .learn.");
				return true;
			}
			int learned = 0;
			long spent = 0;
			int needSp = 0;
			int needBook = 0;
			boolean progress = true;
			while (progress && (learned < 500))
			{
				progress = false;
				for (SkillLearn learn : SkillTreeData.getInstance().getAvailableSkills(player, player.getPlayerClass(), false, false))
				{
					if (_needsBooks && !learn.getRequiredItems().isEmpty())
					{
						needBook++;
						continue;
					}
					final long cost = _costsSp ? learn.getLevelUpSp() : 0;
					if (player.getSp() < cost)
					{
						needSp++;
						continue;
					}
					final Skill skill = SkillData.getInstance().getSkill(learn.getSkillId(), learn.getSkillLevel());
					if (skill == null)
					{
						continue;
					}
					if (cost > 0)
					{
						player.setSp(player.getSp() - cost);
					}
					player.addSkill(skill, true);
					learned++;
					spent += cost;
					progress = true;
				}
				if (progress)
				{
					needSp = 0;
					needBook = 0;
				}
			}
			if (learned > 0)
			{
				player.sendSkillList();
				player.broadcastUserInfo();
			}
			player.sendMessage((learned == 0) ? "No new skills to learn at your level." : ("Learned " + learned + " skill level(s)" + (_costsSp ? (" for " + spent + " SP") : "") + "."));
			if (needSp > 0)
			{
				player.sendMessage(needSp + " more need SP you do not have yet.");
			}
			if (needBook > 0)
			{
				player.sendMessage(needBook + " more need a spellbook or other item: learn those at your trainer.");
			}
			return true;
		}

		@Override
		public String[] getCommandList()
		{
			return new String[]
			{
				"learn"
			};
		}
	}

	private static class Settings
	{
		boolean gmOnly;
		String fighter;
		String mage;
		boolean buffSummon;
		int duration;
		boolean manaWithFullbuff;
		int manaPercent;
		int manaSeconds;
	}

	private static class Commands implements IVoicedCommandHandler
	{
		private static final String[] COMMANDS =
		{
			"fullbuff",
			"heal",
			"cleanse",
			"mana"
		};

		private final Settings _s;
		private static final int MANA_FLOW_SKILL = 7060;

		Commands(Settings s)
		{
			_s = s;
		}

		void manaTick()
		{
			for (Player player : World.getInstance().getPlayers())
			{
				try
				{
					if (player.getEffectList().isAffectedBySkill(MANA_FLOW_SKILL))
					{
						refill(player);
					}
					final Summon summon = player.getSummon();
					if ((summon != null) && summon.getEffectList().isAffectedBySkill(MANA_FLOW_SKILL))
					{
						refill(summon);
					}
				}
				catch (Exception e)
				{
					// Never let one character stop the ticker.
				}
			}
		}

		private void refill(Creature creature)
		{
			if (creature.isDead() || (creature.getCurrentMp() >= creature.getMaxMp()))
			{
				return;
			}
			creature.setCurrentMp(Math.min(creature.getMaxMp(), creature.getCurrentMp() + ((creature.getMaxMp() * _s.manaPercent) / 100.0)));
		}

		private void giveManaFlow(Creature target)
		{
			final Skill skill = SkillData.getInstance().getSkill(MANA_FLOW_SKILL, 1);
			if (skill != null)
			{
				skill.applyEffects(target, target, false, _s.manaSeconds > 0 ? _s.manaSeconds : 18000);
			}
		}

		@Override
		public boolean onCommand(String command, Player player, String params)
		{
			if (player == null)
			{
				return false;
			}
			if (_s.gmOnly && !player.isGM())
			{
				player.sendMessage("Only GMs can use ." + command + ".");
				return true;
			}

			String arg = params == null ? "" : params.trim().toLowerCase();
			boolean off = false;
			if (command.equals("mana") && arg.startsWith("off"))
			{
				off = true;
				arg = arg.substring(3).trim();
			}

			String forcedList = null;
			final List<Creature> targets = new ArrayList<>();
			if (arg.equals("party"))
			{
				if (player.getParty() != null)
				{
					targets.addAll(player.getParty().getMembers());
				}
				else
				{
					targets.add(player);
				}
			}
			else if (arg.equals("target"))
			{
				final WorldObject target = player.getTarget();
				if ((target == null) || !target.isCreature())
				{
					player.sendMessage("Select a target first.");
					return true;
				}
				targets.add(target.asCreature());
			}
			else
			{
				targets.add(player);
				if (arg.equals("fighter"))
				{
					forcedList = _s.fighter;
				}
				else if (arg.equals("mage"))
				{
					forcedList = _s.mage;
				}
			}

			int done = 0;
			for (Creature target : targets)
			{
				switch (command)
				{
					case "fullbuff":
					{
						String list = forcedList;
						if (list == null)
						{
							list = (target.isPlayer() && ((Player) target).isMageClass()) ? _s.mage : _s.fighter;
						}
						done += buff(player, target, list);
						if (target.isPlayer())
						{
							final Player p = (Player) target;
							if (_s.buffSummon && (p.getSummon() != null))
							{
								buff(player, p.getSummon(), _s.fighter);
							}
							if (_s.manaWithFullbuff)
							{
								giveManaFlow(p);
								if (p.getSummon() != null)
								{
									giveManaFlow(p.getSummon());
								}
							}
						}
						break;
					}
					case "heal":
					{
						target.setCurrentHpMp(target.getMaxHp(), target.getMaxMp());
						target.setCurrentCp(target.getMaxCp());
						done++;
						break;
					}
					case "cleanse":
					{
						target.stopAllEffects();
						done++;
						break;
					}
					case "mana":
					{
						if (off)
						{
							target.getEffectList().stopSkillEffects(SkillFinishType.REMOVED, MANA_FLOW_SKILL);
						}
						else
						{
							giveManaFlow(target);
						}
						done++;
						break;
					}
				}
			}
			switch (command)
			{
				case "fullbuff":
					player.sendMessage(".fullbuff: " + targets.size() + " target(s), " + done + " buffs applied" + (_s.manaWithFullbuff ? ", Mana Flow on." : "."));
					break;
				case "mana":
					player.sendMessage(".mana: Mana Flow " + (off ? "removed from " : "given to ") + done + " character(s).");
					break;
				default:
					player.sendMessage("." + command + ": done on " + targets.size() + " target(s).");
			}
			return true;
		}

		private int buff(Player gm, Creature target, String list)
		{
			int count = 0;
			final StringBuilder missing = new StringBuilder();
			for (String token : list.split(","))
			{
				token = token.trim();
				if (token.isEmpty())
				{
					continue;
				}
				try
				{
					final String[] parts = token.split(":");
					final int id = Integer.parseInt(parts[0].trim());
					final int level = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : SkillData.getInstance().getMaxLevel(id);
					final Skill skill = level > 0 ? SkillData.getInstance().getSkill(id, level) : null;
					if (skill == null)
					{
						missing.append(' ').append(token);
						continue;
					}
					if (_s.duration > 0)
					{
						skill.applyEffects(target, target, false, _s.duration);
					}
					else
					{
						skill.applyEffects(target, target);
					}
					count++;
				}
				catch (NumberFormatException e)
				{
					missing.append(' ').append(token);
				}
			}
			if (missing.length() > 0)
			{
				gm.sendMessage("Skipped unknown buff IDs:" + missing);
			}
			return count;
		}

		@Override
		public String[] getCommandList()
		{
			return COMMANDS;
		}
	}
}
