# Generates the launcher icon and TV banner (a handset sitting on a couch) as SVG.
# Run art/render.sh to regenerate the PNG resources.
# The handset outline is the "call" glyph from Google Material Icons (Apache-2.0).
BG, SOFA, SOFA_DARK, SOFA_LIGHT, PHONE = '#10352f', '#f2a541', '#c97f22', '#f9bd63', '#ffffff'

# Drawn in a 200 x 200 box.
couch = f'''
  <rect x="34" y="62" width="132" height="78" rx="22" fill="{SOFA_DARK}"/>
  <rect x="16" y="98" width="38" height="66" rx="17" fill="{SOFA}"/>
  <rect x="146" y="98" width="38" height="66" rx="17" fill="{SOFA}"/>
  <rect x="44" y="124" width="112" height="40" rx="8" fill="{SOFA}"/>
  <rect x="46" y="124" width="108" height="14" rx="7" fill="{SOFA_LIGHT}"/>
  <rect x="34" y="160" width="12" height="16" rx="4" fill="{SOFA_DARK}"/>
  <rect x="154" y="160" width="12" height="16" rx="4" fill="{SOFA_DARK}"/>
  <!-- handset, lounging on the seat -->
  <path transform="translate(60 40) scale(3.5)" fill="{PHONE}" d="M6.62 10.79c1.44 2.83 3.76 5.14 6.59 6.59l2.2-2.2c.27-.27.67-.36 1.02-.24 1.12.37 2.33.57 3.57.57.55 0 1 .45 1 1V20c0 .55-.45 1-1 1C10.61 21 3 13.39 3 4c0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.45.57 3.57.11.35.03.74-.25 1.02l-2.2 2.2z"/>
  <path d="M138 52 a22 22 0 0 1 20 20 M141 36 a38 38 0 0 1 33 33" stroke="#25d366" stroke-width="7" fill="none" stroke-linecap="round"/>
'''

def svg(width, height, body):
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}">{body}</svg>\n'

open('art/icon.svg', 'w').write(svg(200, 200, f'<rect width="200" height="200" rx="40" fill="{BG}"/>{couch}'))
open('art/banner.svg', 'w').write(svg(640, 360, f'<rect width="640" height="360" fill="{BG}"/>'
    f'<g transform="translate(20 70) scale(1.15)">{couch}</g>'
    f'<text x="262" y="202" font-family="Noto Sans, DejaVu Sans, sans-serif" font-size="66" font-weight="bold" fill="#ffffff">Couchcall</text>'))
