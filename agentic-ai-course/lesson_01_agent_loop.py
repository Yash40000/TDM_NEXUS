"""Lesson 1: a deterministic observe-think-act agent loop."""


def observe(world):
    """Read the current world without changing it."""
    return world.copy()


def think(observation):
    """Choose the next action using predictable rules."""
    if not observation["has_water"]:
        return "fill_kettle", "I need water first."
    if not observation["water_is_hot"]:
        return "boil_water", "The water needs to be hot."
    if not observation["tea_is_ready"]:
        return "steep_tea", "The hot water is ready for tea."
    return "finish", "The goal is complete."


def act(action, world):
    """Use the selected action to change the world."""
    if action == "fill_kettle":
        world["has_water"] = True
    elif action == "boil_water":
        world["water_is_hot"] = True
    elif action == "steep_tea":
        world["tea_is_ready"] = True
    elif action != "finish":
        raise ValueError(f"Unknown action: {action}")


def format_observation(observation):
    """Make the world state easy for a beginner to read."""
    return (
        f"water={observation['has_water']}, "
        f"hot={observation['water_is_hot']}, "
        f"tea={observation['tea_is_ready']}"
    )


def run_agent():
    """Repeat observe-think-act until the agent reaches its goal."""
    world = {
        "has_water": False,
        "water_is_hot": False,
        "tea_is_ready": False,
    }

    print("Goal: Make a cup of tea\n")

    for step in range(1, 10):
        observation = observe(world)
        action, reason = think(observation)

        print(f"Step {step}")
        print(f"  OBSERVE: {format_observation(observation)}")
        print(f"  THINK:   {reason}")
        print(f"  ACT:     {action}\n")

        act(action, world)

        if action == "finish":
            print("Result: Tea is ready!")
            return

    raise RuntimeError("Safety limit reached before the goal was completed.")


if __name__ == "__main__":
    run_agent()
