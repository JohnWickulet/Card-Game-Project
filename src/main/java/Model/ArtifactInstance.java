package Model;

import static Model.CardSpecs.Zone.BOARD;

public class ArtifactInstance extends PermanentInstance {

    public ArtifactInstance(ArtifactDefinition definition, PlayerInstance owner) {
        super(definition, BOARD, owner);
    }
}
