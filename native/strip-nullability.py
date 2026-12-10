# Removes absl::Nullable<T> / absl::Nonnull<T> annotations (gone from newer Abseil), keeping T.
import pathlib, re, sys

pattern = re.compile(r'absl::(?:Nullable|Nonnull)<')
total = 0
for path in pathlib.Path(sys.argv[1]).rglob('*'):
    if path.suffix not in ('.h', '.cc') or not path.is_file():
        continue
    text = path.read_text(errors='surrogateescape')
    while match := pattern.search(text):
        depth, i = 1, match.end()
        while depth:
            depth += {'<': 1, '>': -1}.get(text[i], 0)
            i += 1
        text = text[:match.start()] + text[match.end():i - 1] + text[i:]
        total += 1
        path.write_text(text, errors='surrogateescape')
print(total, 'annotations removed')
