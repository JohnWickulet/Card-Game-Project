package Model;

import static Model.CardSpecs.Zone.BOARD;

public class ArtifactInstance extends PermanentInstance {

    public ArtifactInstance(CardDefinition definition, PlayerInstance owner) {
        super(definition, BOARD, owner);
    }
}
