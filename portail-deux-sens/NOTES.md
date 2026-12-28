# Two-way campus portals (paused on 2026-12-28)

A second portal on each campus shows the hub live and leads back to it. The first commit of this branch has the open-air pavilion, the last version that was installed locally. The second has the sunken garden, unfinished: its openings are in earth walls, so the ground hides the hub's blocks that showed beside the pavilion's frame.

Commands: `/campus portail retour [construire|annuler|guide|retirer]`.

- `ed/g1.py` and `ed/pit.py` generate `ViewPortals.java`, `AutumnPortal.java` and `BackPortals.java` from the `*.step2.java` and `*.pavilion.java` files here. The source on this branch also has the anti-xray wait (`hidden(...)` in `ViewPortals.java`), which `g1.py` does not add.
- `tests/` has the bot tests, `rc/` the tools that drive a test game. Replace the `/CHEMIN/...` paths before running them.

Left to do:
- The view turns partly black in the openings from the top of the stairs: add viewpoints along the stairs in `Path(Gate, int)`.
- Steps where a bridge ends above lower ground.
- Tests in survival: crossings both ways, all 14 campuses, several players, unit tests.
- Remove the test settings (`vp.*` properties, VPLOG and VPDUG prints).
- Nothing of the other side may show past the obsidian frame.
