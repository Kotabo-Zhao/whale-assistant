## Brand & Style

This design system embraces a tactile, playful Japanese manga sketchbook aesthetic centered around energetic, hyper-expressive doodle storytelling. Inspired by the chaotic joy, determination, and whimsical cuteness of characters like Usagi, the interface feels like an interactive colored manga panel: authentic warm textured paper, crisp hand-inked borders, vibrant sweet-pastry accents, and lively onomatopoeia markers.

### Visual Style Characteristics
- **Hand-Drawn Comic Craft:** Interface elements possess the deliberate, confident presence of pen-and-ink illustrations. Thick espresso ink contours frame every interactive container, badge, and card.
- **Hard Retro Pop Shadows:** Zero fuzzy diffusion or muddy drop shadows. Every elevated component casts a sharp, physical, unblurred ink drop-shadow (offset 3px to 4px) evoking comic printing plates and die-cut sticker sheets.
- **Playful Character Expressions:** Micro-interactions mimic manga animations—slight rotation shakes, comic speed ticks, bouncy button presses, and speech bubble tails that directly anchor interactive dialogue to characters and notifications.
- **Target Experience:** Warm, delightfully chaotic, comforting, yet highly legible and mechanically precise for modern digital interfaces.

## Layout & Spacing

Layouts follow a structured manga panel grid. Rather than seamless invisible divisions, layout sections can be treated as dynamic comic frames surrounded by generous whitespace.

### Grid Rhythm & Adapting
- **Desktop (1024px+):** 12-column layout with `margin: 2.5rem` and `gutter: 1.5rem`. Panels can span asymmetrical configurations (e.g., 8-column primary storyboard with a 4-column side sketchbook drawer).
- **Tablet (768px - 1023px):** 8-column layout with `margin: 1.5rem` and `gutter: 1rem`.
- **Mobile (< 768px):** 4-column layout with `margin: 1rem` and `gutter: 0.75rem`. Panels stack vertically into continuous comic strips with `space-md` gaps.
- Spacing inside cards and surfaces maintains airy padding so thick borders never crowd the typography.

## Elevation & Depth

Visual hierarchy is established strictly via **crisp comic offset drop shadows and physical ink outlines**—never via blurry gradient shadows or subtle alpha hazes.

### Offset Shadow System
- **Level 0 (Flat Paper):** No shadow. Elements rest flush on the `#FFFDF3` background with a `2px solid #3B2818` stroke. Used for inline inputs and secondary panel areas.
- **Level 1 (Stickers & Chips):** `2.5px solid #3B2818` outline with `2px 2px 0px #3B2818`. Used for interactive tags, filter pills, and small sound effect badges.
- **Level 2 (Cards & Buttons):** `2.5px solid #3B2818` outline with `3px 3px 0px #3B2818` (or `4px 4px 0px #3B2818` on desktop). Used for interactive cards, primary CTAs, and popovers.
- **Level 3 (Modals & Floating Panels):** `3px solid #3B2818` outline with `6px 6px 0px #3B2818`.

### Tactile Press State
When a button or interactive card is pressed (`:active`), the element shifts down and right by `2px` or `3px`, reducing the offset shadow to `1px 1px 0px #3B2818` or `0 0 0`, simulating a mechanical "click-in" onto the sketchbook paper.

## Components

### Buttons
- **Primary Button (Chunky Honey Pill):** Background `#FFD84D`, border `2.5px solid #3B2818`, hard shadow `3px 3px 0 #3B2818`, border-radius `9999px`. Font `Rubik`, weight `700`, text `#3B2818`. Hover: slight rotation (`-1deg` or `1deg`). Active: translate `3px 3px` with shadow `0 0 0`.
- **Secondary Button (Strawberry Squircle):** Background `#FF8FA3`, border `2px solid #3B2818`, hard shadow `3px 3px 0 #3B2818`, border-radius `0.75rem`. Text `#3B2818`.
- **Ghost/Outline Button:** Background `#FFF9E6`, border `2px solid #3B2818`, shadow `2px 2px 0 #3B2818`.

### Cards & Manga Panels
- **Sketchbook Card:** Background `#FFF9E6`, border `2.5px solid #3B2818`, shadow `4px 4px 0 #3B2818`, border-radius `1rem`. Internal padding `space-md` to `space-lg`.
- **Sticker Card:** Slightly tilted variant (`transform: rotate(-0.75deg)`) for featured content or notifications, sporting a small tape or pin visual motif at the top edge.

### Chips & Sound Effect Badges (Onomatopoeia)
- **Sound Effect Badge (e.g., プルャ, 呜哇, ドヤ):** Background `#FFD84D`, `#A2DDF7`, or `#FF8FA3`, border `2px solid #3B2818`, shadow `2px 2px 0 #3B2818`, border-radius `9999px`. Padding `0.25rem 0.75rem`. Font `Rubik 800`.
- **Filter Chips:** Background `#FFFDF3`, border `2px solid #3B2818`, border-radius `9999px`. Active state shifts fill to `#BBE1B5` with a visible inner check icon.

### Form Inputs & Text Fields
- **Input Box:** Surface `#FFFDF3`, border `2px solid #3B2818`, shadow `2px 2px 0 #3B2818`, border-radius `0.5rem`. Focus state: border color remains `#3B2818`, shadow expands to `3px 3px 0 #FFD84D`, zero browser glow.
- **Placeholder:** Colored in a muted warm tone (`#8E7561`).

### Checkboxes & Radios
- **Checkbox:** `22px x 22px` squircle (`0.35rem` radius), `2px solid #3B2818`, background `#FFFDF3`, shadow `2px 2px 0 #3B2818`. Checked state: background `#FFD84D` with a bold hand-inked espresso checkmark glyph.
- **Radio Button:** Circular container with identical borders and hard shadow, inner active indicator is a solid `#3B2818` inked dot.

### Speech Bubble Dialogue Box
- Surface `#FFF9E6` with `2.5px solid #3B2818`, shadow `3px 3px 0 #3B2818`, rounded `1rem`. Includes a dynamic comic triangle tail pointing either left or bottom-left toward the speaker's avatar, bordered seamlessly in `#3B2818`.