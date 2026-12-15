# Snow Golem Auto

Client-side Fabric mod for **Minecraft 26.2**. Needs Fabric Loader and Fabric API.

Two keybinds (Options > Controls > Key Binds > "Snow Golem Auto"):

| Default | Action |
|---------|--------|
| **G** | Builds a snow golem on the block you look at (2 Snow Blocks + a Carved Pumpkin or Jack o'Lantern) and then kills it. Press again to cancel. |
| **J** | **Automatic mode** (toggle): walks to a free spot nearby, builds a snow golem, shears the pumpkin (if you have Shears), kills it, picks the pumpkin up and repeats. Stops when Snow Blocks or pumpkins run out. Press J (or G) again to stop. |
| **H** | Shears the pumpkin off the nearest snow golem (takes Shears from hotbar/inventory). |

The items can be anywhere in the inventory: they are switched to / swapped into the hand automatically.
Only vanilla block placing, attacking and entity interaction are used, so it works on servers.

Download the JAR from the **Releases** page (built by GitHub Actions on every push).
