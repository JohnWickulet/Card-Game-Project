package common;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import common.CardSpecs.*;

import java.util.Set;

@JsonTypeInfo(
        use = JsonTypeInfo.Id.NAME,
        include = JsonTypeInfo.As.EXISTING_PROPERTY,
        property = "cardType",
        visible = true
)
@JsonSubTypes({
        @JsonSubTypes.Type(value = UnitDefinition.class,     name = "UNIT"),
        @JsonSubTypes.Type(value = ChampionDefinition.class, name = "CHAMPION"),
        @JsonSubTypes.Type(value = UpgradeDefinition.class,  name = "UPGRADE"),
        @JsonSubTypes.Type(value = ArtifactDefinition.class, name = "ARTIFACT"),
        @JsonSubTypes.Type(value = EventDefinition.class,    name = "EVENT")
})

public abstract class CardDefinition {
    private String id;
    private String name;
    private CardType cardType;
    private int cost;
    private Set<Aspect> aspects = Set.of();
    private boolean collectible = true;
    private String image;
    private String text;

    public String getId(){ return id;}
    public String getName(){ return name;}
    public CardType getCardType(){ return cardType;}
    public int getCost(){ return cost;}
    public Set<Aspect> getAspects(){ return aspects;}
    public boolean isCollectible(){ return collectible;}
    public String getImage(){ return image;}
    public String getText(){ return text;}
}
