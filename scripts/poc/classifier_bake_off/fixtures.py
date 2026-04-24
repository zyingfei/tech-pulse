"""Labeled candidate entities for the classifier bake-off."""

FIXTURES: list[tuple[str, str, bool]] = [
    # (label, description, is_tech_expected)
    # Obvious tech
    ("Python", "Programming language, general-purpose.", True),
    ("React", "JavaScript library for building user interfaces.", True),
    ("Kubernetes", "Open-source container orchestration system.", True),
    ("PostgreSQL", "Open-source relational database management system.", True),
    ("Meta Platforms", "American multinational technology conglomerate.", True),
    ("Apple Inc.", "American multinational technology company.", True),
    ("Anthropic", "American AI safety research company, creator of Claude.", True),
    ("Nvidia", "American technology company, designer of GPUs.", True),
    ("Databricks", "American enterprise software company.", True),
    ("HashiCorp", "American software company, creator of Terraform.", True),
    # Obvious non-tech
    ("Barack Obama", "44th President of the United States.", False),
    ("The Beatles", "English rock band from Liverpool.", False),
    ("Tokyo", "Capital and largest city of Japan.", False),
    ("Banana", "Elongated edible fruit produced by Musa plants.", False),
    ("Shakespeare", "English playwright, poet, and actor.", False),
    ("Amazon River", "River in South America, largest by discharge.", False),
    ("Cristiano Ronaldo", "Portuguese professional footballer.", False),
    ("Tesla Roadster", "Two-seater sports car by Tesla Motors.", False),
    ("NASA", "National Aeronautics and Space Administration.", False),
    ("Pizza", "Italian dish, flatbread with toppings.", False),
    # Borderline / likely-to-disagree
    ("Tesla", "American electric vehicle and clean energy company.", True),
    ("Goldman Sachs", "American multinational investment bank.", False),
    ("Discord", "American social platform for voice, video, text.", True),
    ("Fitbit", "American consumer electronics, activity trackers.", True),
    ("Stripe", "American financial technology company.", True),
]

