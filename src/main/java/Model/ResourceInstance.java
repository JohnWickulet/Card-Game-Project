package Model;

import static Model.CardSpecs.Zone.RESOURCE;

public class ResourceInstance extends PermanentInstance {
    public ResourceInstance(CardDefinition definition, PlayerInstance owner) {
        super(definition, RESOURCE, owner);
    }

    @Override
    public void tap() {
        if (!isTapped) {
            isTapped = true;
            this.owner.curResources--;
        }
    }

    @Override
    public void untap() {
        if (isTapped) {
            isTapped = false;
            this.owner.curResources++;
        }
    }
}
