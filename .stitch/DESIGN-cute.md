## Brand & Style

Whale Assistant (鲸鱼助手) is a flagship mobile AI personal assistant designed with a **Liquid Glass** aesthetic—blending Apple VisionOS spatial translucency with iOS 26's tactile, fluid clarity. The personality is **serene, intelligent, and gently playful ("cute" without being childish)**: like a calm oceanic companion that surfaces insights effortlessly.

- **Target Audience:** Everyday mobile users seeking a warm, frictionless, and visually restorative AI assistant for daily planning, quick answers, and creative tasks.
- **Emotional Response:** Calmness, clarity, and delight—achieved through luminous atmospheric depth, zero visual clutter, and soft, responsive glass surfaces.
- **Design Style:** **Glassmorphism + Minimalism.** Translucent frosted glass layers (`backdrop-blur`), prismatic specular top-edge highlights, and generous breathing room over a luminous oceanic mist canvas.

## Layout & Spacing

The design system uses a **fluid mobile-first grid** with generous outer margins (`1.25rem` / `20px`) and `0.75rem` (`12px`) gutters, ensuring floating glass cards and chat bubbles never feel cramped against screen edges.

- **Breathing Room:** Conversational threads use `space-md` (`16px`) vertical rhythm between different speakers and `space-sm` (`8px`) between consecutive bubbles from the same speaker.
- **Responsive Adaptation:**
  - **Mobile (< 640px):** Single-column fluid layout with `1.25rem` outer margins and full-width floating input dock.
  - **Tablet (640px – 1024px):** Centered conversational column constrained to `640px` max-width, with `1.5rem` margins.
  - **Desktop (> 1024px):** Centered `720px` max-width stage with optional collapsible glass sidebar for conversation history.

## Elevation & Depth

Depth is achieved through **Liquid Glassmorphism** rather than heavy drop shadows:

- **Backdrop Blur:** Primary floating surfaces (navigation bars, input dock, modal sheets) use `backdrop-filter: blur(24px) saturate(180%)`. Secondary cards and AI chat bubbles use `blur(16px) saturate(150%)`.
- **Prismatic Specular Highlights:** Every glass surface features a crisp `1px` inner top-edge highlight (`rgba(255, 255, 255, 0.85)`) simulating overhead light refraction, paired with a subtle `1px` outer border (`rgba(255, 255, 255, 0.4)`).
- **Ambient Shadows:** Soft, diffused shadows tinted with cool oceanic slate (`0 8px 32px rgba(26, 34, 51, 0.06)`) lift floating elements gently off the mist background.

## Components

- **Chat Bubbles:**
  - **AI (Whale Assistant):** Translucent frosted white (`rgba(255, 255, 255, 0.68)`), `blur(16px)`, `rounded-2xl`, with a `1px` specular top highlight and `space-md` internal padding.
  - **User:** Soft sky-blue glass (`rgba(43, 130, 255, 0.14)`) with a subtle `#2B82FF` border tint (`rgba(43, 130, 255, 0.25)`) and `#1A2233` text for effortless contrast.
- **Floating Input Dock:** Pill-shaped frosted glass bar (`blur(24px)`) anchored at the bottom with safe-area padding, housing a clean text field, voice-mode aurora indigo (`#7C6BFF`) trigger, and a primary `#2B82FF` send button.
- **Buttons:**
  - **Primary:** Solid `#2B82FF` pill with subtle inner top-edge sheen and soft blue glow (`0 4px 14px rgba(43, 130, 255, 0.28)`).
  - **Secondary / Glass:** Translucent white glass pill with `#1A2233` label and `1px` white border.
- **Suggestion Chips:** Compact, scrollable glass pills (`rgba(255, 255, 255, 0.55)`) above the input dock for quick prompts, featuring a subtle `#7C6BFF` icon accent.
- **Cards & Lists:** Grouped inside `rounded-2xl` frosted containers with `space-md` padding and hairline `rgba(26, 34, 51, 0.06)` dividers.
- **Checkboxes & Radio Buttons:** Rounded squares (`0.375rem`) and circles with `#2B82FF` active fills and smooth spring scale transitions.