// Recovered from the compiled BendingBooks 1.0.2 core (the original source file was lost).
// It rebuilds to the same classes and methods. Cleanups welcome.
package dev.bendingbooks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.AbilityDescription.Sequence;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.registry.Registries;

final class AbilityPool {
    private final Map<Element, AbilityDescription> starters = new EnumMap(Element.class);
    private final Map<Element, List<AbilityDescription>> learnable = new EnumMap(Element.class);
    private final Map<Element, List<AbilityDescription>> passives = new EnumMap(Element.class);
    private final Set<AbilityDescription> managed = new LinkedHashSet();

    AbilityPool(Map<Element, String> starterNames, boolean freePassives, Logger log) {
        for (Element element : Element.values()) {
            this.learnable.put(element, new ArrayList());
            this.passives.put(element, new ArrayList());
            String name = (String)starterNames.get(element);
            AbilityDescription starter = name == null ? null : Registries.ABILITIES.fromString(name);
            if (starter == null) {
                log.warning("Starter ability '" + name + "' for " + element + " was not found in Bending.");
            } else {
                this.starters.put(element, starter);
            }
        }

        for (AbilityDescription desc : Registries.ABILITIES) {
            if (!desc.hidden() && desc.elements().size() == 1) {
                Element element = (Element)desc.elements().iterator().next();
                this.managed.add(desc);
                if (!desc.equals(this.starters.get(element))) {
                    boolean passive = !desc.canBind() && !(desc instanceof Sequence);
                    if (passive && freePassives) {
                        ((List)this.passives.get(element)).add(desc);
                    } else {
                        ((List)this.learnable.get(element)).add(desc);
                    }
                }
            }
        }
    }

    AbilityDescription starter(Element element) {
        return (AbilityDescription)this.starters.get(element);
    }

    List<AbilityDescription> learnable(Element element) {
        return Collections.unmodifiableList((List)this.learnable.get(element));
    }

    boolean isFree(AbilityDescription desc) {
        Element element = elementOf(desc);
        return element != null && (desc.equals(this.starters.get(element)) || ((List)this.passives.get(element)).contains(desc));
    }

    boolean isManaged(AbilityDescription desc) {
        return this.managed.contains(desc);
    }

    Set<AbilityDescription> managed() {
        return Collections.unmodifiableSet(this.managed);
    }

    static Element elementOf(AbilityDescription desc) {
        return desc.elements().size() == 1 ? (Element)desc.elements().iterator().next() : null;
    }
}
