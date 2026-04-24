from scripts.poc.classifier_bake_off.fixtures import FIXTURES
from scripts.poc.classifier_bake_off.__main__ import _parse_args, _selected_approaches


def test_fixtures_are_well_formed() -> None:
    assert len(FIXTURES) == 25
    assert {is_tech for _, _, is_tech in FIXTURES} == {False, True}

    labels = set()
    for label, description, is_tech in FIXTURES:
        assert isinstance(label, str)
        assert label.strip()
        assert label not in labels
        labels.add(label)
        assert isinstance(description, str)
        assert description.strip()
        assert isinstance(is_tech, bool)


def test_all_approach_is_local_only() -> None:
    args = _parse_args(["--approach=all"])

    assert _selected_approaches(args.approach) == ["embedding", "gliner"]
