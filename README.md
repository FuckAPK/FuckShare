# FuckShare

## features:
- remove metadata for images (jpeg, png and webp)
- sniff file type and rename extension
- configure share-target exclusions, including disabled apps and components

## Share-target management

The top-right menu has two independent display filters:
- **Show disabled apps** is on by default and controls app-level visibility.
- **Show disabled components** is off by default and controls each Activity's own
  enabled state, including Manifest defaults and explicit component overrides.

Both options remember your selection. An app being disabled does not mean its
components are individually disabled. App and component disabling are marked
separately in the list.
Groups with no visible Activities are hidden; group counts and bulk exclusion
changes apply only to visible Activities.
The display filter never changes rule validity: **Remove inactive exclusions**
keeps rules for installed, discoverable disabled targets even when they are hidden.
