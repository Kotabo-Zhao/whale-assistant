## Brand & Style

The design system blends nostalgic 16-bit SNES/GBA pixel RPG aesthetics with modern HD-2D clarity and warmth. Designed for gamers, creators, and productivity seekers who view their digital workflow through an adventure-game lens, the interface turns everyday AI assistance into an interactive RPG companion journey.

### Design Aesthetic: HD-2D Tactile Pixel Craft
- **Nostalgic Precision**: Crisp 2px structural pixel outlines, stepped drop shadows (3px 3px hard offsets), and beveled panel insets paired with ultra-clean modern typography for legibility.
- **Warm Fantasy Pastoral**: Rich parchment creams, mint under-tones, and deep evergreen pine borders evoke comfortable pastoral towns, magical guilds, and adventure logbooks.
- **Micro-Delight & Tactility**: Buttons exhibit physical 2-frame down-press states (`translate(2px, 2px)` with shadow collapse), reminiscent of physical gamepad actuation.

## Layout & Spacing

The layout is structured around an authentic 8px baseline grid to maintain modular pixel harmony across viewport scales.

### Spatial Structure
- **Desktop / Tablet**: 12-column fixed-max layout (max-width `1200px`) centered with fixed status HUD pinned at the top, a 3-column inventory/codex side rail, and a central command stage.
- **Mobile**: Fluid single-column view anchored between the top RPG Status HUD and the fixed 40px Bottom Navigation bar.
- **Rhythm**: Component interiors strictly adhere to multi-step padding increments (`space-sm` for compact item slots, `space-md` for standard dialogue blocks, `space-lg` for modal dialogue overlays).

## Elevation & Depth

This design system rejects blurred Gaussian drop shadows and translucent blurs in favor of authentic 16-bit physical stepping:

### Hard Stepped Shadows
- **Level 1 (Tokens / Chips / Interactive slots)**: `box-shadow: 2px 2px 0px #182921;`
- **Level 2 (Cards / Chat Bubbles / HUD Containers)**: `box-shadow: 3px 3px 0px #182921;`
- **Level 3 (Modal Windows / Floating Menus)**: `box-shadow: 5px 5px 0px #182921;`

### Insets and Sunken Panels
To convey sunken inventories or active text-input fields, use inverted inner shadows:
- `box-shadow: inset 2px 2px 0px rgba(24, 41, 33, 0.25), inset -1px -1px 0px #FFFFFF;`
- Inset panels sit atop `#E2EDDE`, creating tactile physical wells for items and chat logs.

## Components

### 1. Dialogue Box Chat Bubbles
- **Container**: Solid 2px `#182921` border, `#EBF3E8` fill, `3px 3px 0px #182921` hard stepped shadow.
- **Corner Brackets**: 4 corner L-bracket accents in `#3A5245` inset by 3px from container edge.
- **Speaker Tag**: Detached label badge overlapping the top-left boundary, `#2563EB` fill, white `#FFFFFF` text in `label-sm`, encased in a 2px `#182921` frame.
- **Cursor Indicator**: Animated bouncing inverted chevron (▼) in `#D97706` at the bottom-right for completed responses.

### 2. Retro RPG Status HUD Header
- **Container**: Pinned horizontal bar across viewport top; `#F6F9F3` fill with a bottom 2px `#182921` border and 2px drop shadow.
- **Whale Familiar Avatar**: 40×40px pixel-art portrait framed in double-lined `#182921` borders with a gold level pip (`Lv.88`).
- **Vitality / Magic Meters**:
  - HP Bar: 8px tall track in `#182921` with `#16A34A` fill, segmented by 1px vertical tick lines every 20%.
  - MP Bar: 8px tall track in `#182921` with `#7C3AED` fill.

### 3. Arcade Command Composer (Input Bar)
- **Top Row (Command Buttons)**: Horizontal group of 4 tactile buttons: `ACTION`, `ITEM`, `MAGIC`, `TALK`.
  - Inactive: `#E2EDDE` background, `#182921` text, `2px 2px 0px #182921` shadow.
  - Active: `#2563EB` fill, white text, pressed down (`transform: translate(2px, 2px); box-shadow: none`).
- **Text Area**: Sunken well (`#E2EDDE`) with 2px inset pixel border and blinking square pixel cursor.
- **Send Trigger**: Sized as a prominent arcade command labeled `RUN / EXECUTE`, colored in `#D97706` with high-contrast `#0E1B15` bold type.

### 4. Inventory Item Cards & Badges
- **Item Slot**: 48×48px square well, `#E2EDDE` background with 2px solid `#182921` outline.
- **Badge Indicators**:
  - Stack Count (`x99`): Fixed bottom-right corner badge, `#182921` background, `#F6F9F3` text in `label-sm`.
  - Tier Marker (`Lv.42`): Fixed top-left corner badge in `#D97706`.

### 5. Checkboxes, Radio Buttons & Sliders
- **Checkbox**: 16×16px square with 2px `#182921` border. Checked state displays a solid 8×8px centered `#16A34A` square.
- **Radio Button**: 16×16px diamond shape (`clip-path: polygon(50% 0%, 100% 50%, 50% 100%, 0% 50%)`). Active state fills the inner core with `#2563EB`.

### 6. Compact 40px Retro Bottom Navigation Bar
- **Dimensions**: Fixed 40px height, flush bottom boundary.
- **Tabs**: 4 equal slots for 对话 (Chat), 记忆 (Memory/Codex), 工具 (Tools/Items), 设置 (Settings).
- **Icons & Text**: 16×16px monochrome pixel-grid icons paired with `label-sm` labels below. Active item gets an inverted `#182921` background with `#EBF3E8` icon and text.