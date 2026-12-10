package dev.korrapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

import me.moros.bending.api.ability.Ability;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.SequenceBuilder;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.addon.Addon;
import me.moros.bending.api.addon.BendingContext;
import me.moros.bending.api.locale.Translation;
import me.moros.bending.api.registry.Registries;
import net.kyori.adventure.key.Key;

/** Bending addon that adds ProjectKorra abilities missing from Bending. */
public final class KorraPack implements Addon {
  private static final Logger LOG = Logger.getLogger("KorraPack");

  private final List<AbilityDescription> abilities = new ArrayList<>();
  private final Map<String, String> lang = new LinkedHashMap<>();

  @Override
  public void load(BendingContext context) {
    ConfPresets.apply();
    // ---- Air
    ability("AirSuction", Air.AirSuction::new, Element.AIR,
      "A gust of air that pulls whatever it hits toward you.",
      "Left click to send out a gust. Anything it hits gets pulled back to you.", Activation.ATTACK);
    ability("Suffocate", Air.Suffocate::new, Element.AIR,
      "Steal the air from around a target's head, choking and blinding them.",
      "Hold sneak while looking at a target within 12 blocks. Keep sneaking and stay within range to keep choking them.", Activation.SNEAK);
    sequence("AirSweep", Air.AirSweep::new, Element.AIR,
      "A wide arc of air that throws back everything in front of you.",
      b -> b.add(get("AirSwipe"), Activation.ATTACK, Activation.ATTACK).add(get("AirBurst"), Activation.SNEAK, Activation.ATTACK));
    sequence("AirStream", Air.AirStream::new, Element.AIR,
      "A stream of air you steer with your eyes, carrying anything it catches.",
      b -> b.add(get("AirShield"), Activation.SNEAK).add(get("AirSuction"), Activation.ATTACK).add(get("AirBlast"), Activation.ATTACK));
    sequence("Twister", Air.Twister::new, Element.AIR,
      "A travelling tornado that lifts and spins anyone it passes.",
      b -> b.add(get("AirShield"), Activation.SNEAK).add(get("Tornado"), Activation.SNEAK).add(get("AirBlast"), Activation.ATTACK));

    // ---- Water (ice, blood)
    ability("Surge", Water.Surge::new, Element.WATER,
      "Shape a water source into a crashing wave or a protective wall.",
      "Near water: left click to send a wave that pushes enemies. Hold sneak to raise a wall of water in front of you that blocks projectiles.",
      Activation.ATTACK, Activation.SNEAK);
    ability("WaterArms", Water.WaterArms::new, Element.WATER,
      "Form two arms of water that lash out at your enemies.",
      "Sneak near water to form the arms. Left click to lash with them (24 lashes or 30 seconds). Sneak again to drop them.",
      Activation.SNEAK, Activation.ATTACK);
    ability("IceBlast", Water.IceBlast::new, Element.WATER,
      "Hurl a solid block of ice that slows and freezes what it hits.",
      "Sneak while looking at ice, snow or water to select it, then left click to launch it.",
      Activation.SNEAK, Activation.ATTACK);
    sequence("IceBullet", Water.IceBullet::new, Element.WATER,
      "Fire a rapid stream of ice shards.",
      b -> b.add(get("WaterBubble"), Activation.SNEAK).add(get("IceBlast"), Activation.SNEAK));
    sequence("IceWave", Water.IceWave::new, Element.WATER,
      "A freezing wave that traps anyone it hits in a shell of ice.",
      b -> b.add(get("Surge"), Activation.SNEAK).add(get("PhaseChange"), Activation.ATTACK));

    // ---- Earth (metal, lava)
    ability("EarthGrab", Earth.EarthGrab::new, Element.EARTH,
      "Send a line through the ground that traps a target's legs in earth.",
      "Stand on earth. Left click to trap the first target the line reaches. Sneak instead to drag them toward you.",
      Activation.ATTACK, Activation.SNEAK);
    ability("EarthDome", Earth.EarthDome::new, Element.EARTH,
      "Raise a dome of earth around a target, or around yourself.",
      "Left click a target standing on earth to cage them. Sneak to shelter yourself.",
      Activation.ATTACK, Activation.SNEAK);
    ability("Ripple", Earth.Ripple::new, Element.EARTH,
      "Send a ripple through the ground that throws anyone it passes into the air.",
      "Stand on earth and left click in a direction.", Activation.ATTACK);
    ability("Tremorsense", Earth.Tremorsense::new, Element.EARTH,
      "Feel vibrations in the ground to see everyone standing on it, and caves below you.",
      "Stand on earth and tap sneak. Everyone on the ground within 18 blocks glows for 5 seconds.", Activation.SNEAK);
    ability("Extraction", Earth.Extraction::new, Element.EARTH,
      "Metalbending: pull the metal straight out of iron, gold or copper ore.",
      "Left click an iron, gold or copper ore within 6 blocks. Sometimes you get double.", Activation.ATTACK);
    ability("MetalClips", Earth.MetalClips::new, Element.EARTH,
      "Metalbending: throw iron clips that slow your target. Four clips and they're yours to drag around.",
      "Left click to throw a clip (uses 1 iron ingot). After 4 clips on the same target, hold sneak to drag them.",
      Activation.ATTACK, Activation.SNEAK);
    ability("LavaFlow", Earth.LavaFlow::new, Element.EARTH,
      "Lavabending: melt the ground around you into lava, or cool lava back into stone.",
      "Stand on earth and hold sneak to melt the ground around you. Left click lava to cool it into stone.",
      Activation.SNEAK, Activation.ATTACK);
    ability("LavaSurge", Earth.LavaSurge::new, Element.EARTH,
      "Lavabending: fling burning chunks of molten rock from a lava or earth source.",
      "Look near lava or lava-bendable earth within 8 blocks and left click.", Activation.ATTACK);

    // ---- Fire (lightning, combustion already in Bending)
    ability("FireManipulation", Fire.FireManipulation::new, Element.FIRE,
      "Hold a stream of fire and steer it with your gaze.",
      "Hold sneak. The fire follows where you look for up to 6 seconds, burning anyone it touches.", Activation.SNEAK);
    ability("Illumination", Fire.Illumination::new, Element.FIRE,
      "Carry a small flame that lights up the area around you.",
      "Left click to light it, left click again to put it out.", Activation.ATTACK);
    sequence("JetBlast", Fire.JetBlast::new, Element.FIRE,
      "An explosive, extra-fast jet that leaves a trail of black smoke.",
      b -> b.add(get("FireJet"), Activation.SNEAK, Activation.SNEAK_RELEASE)
        .add(get("FireShield"), Activation.SNEAK, Activation.SNEAK_RELEASE).add(get("FireJet"), Activation.ATTACK));
    sequence("JetBlaze", Fire.JetBlaze::new, Element.FIRE,
      "A jet of orange fire that leaves a burning trail and scorches anyone you fly past.",
      b -> b.add(get("FireJet"), Activation.SNEAK, Activation.SNEAK_RELEASE)
        .add(get("Blaze"), Activation.SNEAK, Activation.SNEAK_RELEASE).add(get("FireJet"), Activation.ATTACK));

    // ---- Show moves (one per element)
    ability("Glider", Extra.Glider::new, Element.AIR,
      "Aang's glider. Ride the wind on your staff.",
      "Hold a breeze rod in this slot. While falling, hold sneak to glide and steer with your camera. Look down to dive.",
      Activation.SNEAK);
    ability("IceSlide", Extra.IceSlide::new, Element.WATER,
      "Freeze a path under your feet and skate across land, water or gaps.",
      "Near water, hold sneak to slide in the direction you're looking for up to 6 seconds.", Activation.SNEAK);
    ability("Earthquake", Extra.Earthquake::new, Element.EARTH,
      "King Bumi style: a quake ripples out around you and throws everyone standing on the ground.",
      "Stand on earth and left click.", Activation.ATTACK);
    ability("FireWhip", Extra.FireWhip::new, Element.FIRE,
      "Lash a long whip of fire across a wide arc in front of you.",
      "Left click to swing the whip from right to left.", Activation.ATTACK);

    // ---- Master moves
    ability("AirSphere", Masters.AirSphere::new, Element.AIR,
      "Aang's Avatar State sphere. A giant burst of air that throws everyone out and knocks projectiles from the sky.",
      "Hold sneak for 2 seconds to charge, then let go.", Activation.SNEAK);
    ability("TidalWave", Masters.TidalWave::new, Element.WATER,
      "Raise a huge wall of water that rolls forward and washes everyone away.",
      "Near water, hold sneak for 2 seconds to charge, then let go. The wave rolls where you're facing.", Activation.SNEAK);
    ability("Sinkhole", Masters.Sinkhole::new, Element.EARTH,
      "Open the ground under your enemies, then slam it shut on them.",
      "Stand on earth and left click the ground where you want the pit.", Activation.ATTACK);
    ability("Inferno", Masters.Inferno::new, Element.FIRE,
      "A tornado of fire that follows your aim, dragging people in and burning them.",
      "Left click to summon it, then steer it with your camera for 8 seconds.", Activation.ATTACK);
    ability("CometStrike", Masters.CometStrike::new, Element.FIRE,
      "Call down a burning comet where you're looking.",
      "Hold sneak for 2 seconds to charge, then let go while looking at your target.", Activation.SNEAK);

    // ---- Utility / support
    ability("AirCushion", Utility.AirCushion::new, Element.AIR,
      "Catch someone out of the air so they float down safely.",
      "Left click a player (or nothing, for yourself). Everyone within 3 blocks of them gets slow falling for 8 seconds.", Activation.ATTACK);
    ability("GaleHarvest", Utility.GaleHarvest::new, Element.AIR,
      "A gust that clears leaves, grass and flowers in front of you. Everything drops like you broke it by hand.",
      "Left click to clear about 10 blocks in front of you. Crops are left alone.", Activation.ATTACK);
    ability("HealingRain", Utility.HealingRain::new, Element.WATER,
      "Call a small rain cloud that heals everyone under it.",
      "Near water, left click a spot. The cloud heals anyone under it for 8 seconds.", Activation.ATTACK);
    ability("Purify", Utility.Purify::new, Element.WATER,
      "Wash poison, wither and other bad effects off yourself and everyone around you.",
      "Tap sneak to cleanse everyone within 6 blocks.", Activation.SNEAK);
    ability("EarthSpout", Utility.EarthSpout::new, Element.EARTH,
      "Ride a pillar of earth up into the air.",
      "Stand above earth and left click. Jump to climb (up to 10 blocks), hold sneak to sink. Left click again to drop it.",
      Activation.ATTACK);
    ability("EarthBridge", Utility.EarthBridge::new, Element.EARTH,
      "Raise a 3-wide walkway of earth where you're looking. Look up or down to build stairs.",
      "Stand on earth and left click. The bridge is 24 blocks long and crumbles after 1 minute.", Activation.ATTACK);
    ability("Forge", Utility.Forge::new, Element.FIRE,
      "Smelt whatever you're holding with your own fire: ores, raw food, sand, logs and more.",
      "Hold the stack in your hand and left click.", Activation.ATTACK);
    ability("Hearth", Utility.Hearth::new, Element.FIRE,
      "Set down a warm fire that heals and lights up everyone around it.",
      "Left click the ground. It burns for 20 seconds and heals everyone within 6 blocks.", Activation.ATTACK);

    int count = Registries.ABILITIES.register(abilities);
    try {
      Registries.TRANSLATIONS.register(Translation.create(Key.key("korrapack", "translations"), lang));
    } catch (Exception e) {
      LOG.warning("Could not register KorraPack descriptions: " + e.getMessage());
    }
    LOG.info("KorraPack registered " + count + " abilities.");
  }

  @Override
  public void enable(me.moros.bending.api.game.Game game) {
    try {
      ConfPresets.apply();
      new EarthKeeper(game).start();
      new Systems(game).start();
      new Passives().start();
      AltModes.install();
      new WallSlam(game).start();
      LOG.info("KorraPack 2.4.1: stamina, movement cooldowns, level + enchant damage, Sozin's Comet, water bottles, right-click modes.");
      LOG.info("KorraPack: Collapse and RaiseEarth earth is now permanent.");
    } catch (Exception e) {
      LOG.warning("KorraPack: could not start permanent earth: " + e);
    }
  }

  private AbilityDescription get(String name) {
    for (AbilityDescription desc : abilities) {
      if (desc.key().value().equalsIgnoreCase(name)) {
        return desc;
      }
    }
    AbilityDescription desc = Registries.ABILITIES.fromString(name);
    if (desc == null) {
      throw new IllegalStateException("Bending ability " + name + " not found");
    }
    return desc;
  }

  private <T extends Ability> void ability(String name, Function<AbilityDescription, T> ctor, Element element,
                                           String description, String instructions, Activation first, Activation... rest) {
    try {
      abilities.add(AbilityDescription.builder(name, ctor).element(element).activation(first, rest).build());
      text(name, description, instructions);
    } catch (Exception e) {
      LOG.warning("Skipping " + name + ": " + e.getMessage());
    }
  }

  private <T extends Ability> void sequence(String name, Function<AbilityDescription, T> ctor, Element element,
                                            String description, UnaryOperator<SequenceBuilder> steps) {
    try {
      abilities.add(AbilityDescription.builder(name, ctor).element(element).activation(Activation.SEQUENCE).buildSequence(steps));
      text(name, description, null);
    } catch (Exception e) {
      LOG.warning("Skipping combo " + name + ": " + e.getMessage());
    }
  }

  private void text(String name, String description, String instructions) {
    String base = "bending.ability." + name.toLowerCase(java.util.Locale.ROOT);
    lang.put(base + ".description", description);
    if (instructions != null) {
      lang.put(base + ".instructions", instructions);
    }
  }
}
