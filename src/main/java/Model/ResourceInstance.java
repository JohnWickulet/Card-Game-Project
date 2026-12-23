package Model;

import static Model.CardSpecs.Zone.RESOURCE;

public class ResourceInstance extends PermanentInstance {
    public ResourceInstance(CardDefinition definition) {
        super(definition, RESOURCE);
    }
}
