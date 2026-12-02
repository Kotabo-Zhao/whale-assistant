## Brand & Style

This design system embodies the disciplined precision of native Apple Human Interface Guidelines, tailored specifically for an intelligent, context-aware mobile AI companion. It rejects superficial decorative embellishments, synthetic gradients, and heavy drop shadows in favor of pristine hierarchy, optical clarity, and quiet utility.

The core visual posture is defined by:
- **Quiet Clarity:** Content and conversation take absolute precedence over chrome. The interface recedes smoothly, allowing multimodal responses, cards, and textual reasoning to shine.
- **Physical Structure:** Structural grouping relies on layered flat planes (cards floating over elevated canvas) and crisp hairline separators rather than aggressive depth or colored surfaces.
- **Purposeful Motion & Micro-radius:** Compact corner radii and predictable iOS interaction patterns build muscle memory and reinforce user trust in an agent handling personal data.

## Layout & Spacing

The layout is built around a compact, touch-optimized fluid layout tailored for handheld interaction:

- **Grid & Safe Zones:** A standard single-column or 4-column dynamic grid is employed for mobile screens, expanding to 8 columns on tablet devices. Safe area insets (top notch/dynamic island and bottom home indicator) strictly dictate external clearance.
- **Rhythm & Padding:** All spacing conforms strictly to an 8pt base grid with a 4pt sub-unit for micro-adjustments.
  - Card inner padding: `1rem` (`16px`).
  - Screen edge margins: `1rem` (`16px`) on mobile viewports; expands to `1.5rem` (`24px`) on tablets.
  - Conversation bubble stacks and chip arrays maintain standard `0.5rem` (`8px`) vertical and horizontal gaps.

## Elevation & Depth

This design system avoids heavy shadows, diffused drop blurs, or skeuomorphic gradients. Visual structure is articulated strictly through flat surface contrast and razor-sharp borders:

- **Level 0 (Canvas):** The base window rendered in `#F5F5F7`.
- **Level 1 (Card / Content Surface):** `#FFFFFF` pure white floating surfaces positioned over Level 0. Outlines use a structural 0.5px (or 1px physical) hairline border in `rgba(60, 60, 67, 0.12)`.
- **Level 2 (Modals & Action Sheets):** `#FFFFFF` surfaces layered with standard native backdrop dimming (`rgba(0, 0, 0, 0.25)`).
- **Hairlines & Dividers:** Inset 0.5px dividers (`#E5E5EA`) segment list items and nested metadata, indented to match the typographic start edge.

## Components

### Buttons & Interactive Controls
- **Primary Pill Action:** Height `44px` to `50px`, fully rounded (`9999px`), solid `#007AFF` fill with `#FFFFFF` text (`label-md`). Pressed state darkens to `#0062CC` with immediate `0.98` scale feedback.
- **Secondary / Ghost Pill:** Fully rounded, `#E9E9EB` background with `#007AFF` or `#000000` text. Pressed state darkens to `#DCDCE0`.

### Quick-Action & Prompt Chips
- Horizontally scrollable tag row below prompts. Height `32px` to `36px`, rounded pill silhouette.
- Background: `#FFFFFF` with hairline border `rgba(60, 60, 67, 0.12)`. Text in `label-sm` using `#000000` or `#007AFF`.

### Input & Omnibar Dock
- Fixed bottom dock featuring a floating or docked pill search field.
- Fill: `#E9E9EB` (or `#FFFFFF` with hairline border against canvas). Height `40px` to `48px`, padding `space-sm` to `space-md`.
- Right-aligned circular action triggers (microphone, send arrow) measuring `32px` by `32px`.

### Cards & Structured Response Blocks
- Pure white (`#FFFFFF`) containers over `#F5F5F7` background.
- Radius: `16px`. Hairline border: `rgba(60, 60, 67, 0.12)`. No box shadows.
- Inner padding: `space-lg` (`16px`). Section breaks inside cards use full-bleed or inset `0.5px` dividers (`#E5E5EA`).

### Lists & Settings
- iOS inset grouped list style: pure white cards containing stacked row items separated by `0.5px` hairline dividers inset by `16px`.
- Chevron indicators in `#8E8E93` right-aligned. Row height minimum `44px`.

### Checkboxes & Toggle Controls
- Standard native binary switches: `#34C759` active fill, `#E9E9EB` inactive track, crisp `#FFFFFF` circular knob with subtle native perimeter shadow.