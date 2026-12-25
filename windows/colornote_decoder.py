import csv
import hashlib
import json
import os
import struct
import tkinter as tk
from tkinter import filedialog, messagebox, ttk
import zlib

from Crypto.Cipher import AES
from Crypto.Util.Padding import unpad

MAGIC = b"\x00N\x00O\x00T\x00E"
HEADER_SIZE = 28
SALT = b"ColorNote Fixed Salt"

def decode_backup(data: bytes, password: str):
    if len(data) < HEADER_SIZE or data[:8] != MAGIC:
        raise ValueError("This does not look like a supported ColorNote backup.")
    major, minor, backup_time, active_count = struct.unpack(">iiqi", data[8:28])
    encrypted = data[HEADER_SIZE:]
    if not encrypted or len(encrypted) % 16:
        raise ValueError("Backup data is incomplete.")
    pass_bytes = bytes(ord(ch) & 0xff for ch in (password or "0000"))
    key = hashlib.md5(pass_bytes + SALT).digest()
    plain = AES.new(key, AES.MODE_CBC, iv=b"\0" * 16).decrypt(encrypted)
    plain = unpad(plain, AES.block_size)
    if major == 9:
        plain = zlib.decompress(plain)
    elif major != 8 and plain and plain[0] != 0:
        try:
            plain = zlib.decompress(plain)
        except zlib.error:
            pass
    notes = []
    pos = 0
    while pos < len(plain):
        if len(plain) - pos < 8:
            raise ValueError("Invalid section header.")
        kind, count = struct.unpack_from(">ii", plain, pos)
        pos += 8
        if count < 0 or count > 100000:
            raise ValueError("Invalid record count.")
        for _ in range(count):
            if len(plain) - pos < 4:
                raise ValueError("Incomplete record.")
            length = struct.unpack_from(">i", plain, pos)[0]
            pos += 4
            if length < 2 or length > len(plain) - pos:
                raise ValueError("Invalid record length.")
            record = plain[pos:pos + length]
            pos += length
            if kind != 2:
                continue
            try:
                obj = json.loads(record.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                continue
            note_type = obj.get("type", -1)
            state = obj.get("active_state", 0)
            title = str(obj.get("title") or "")
            if (note_type != 256 and state not in (256, 32)
                and title not in ("syncable_settings", "name_master_password")
                and "note" in obj and state in (0, 16)):
                notes.append(obj)
    return notes, major, minor, backup_time, active_count

def first_value(obj, keys):
    for key in keys:
        value = obj.get(key)
        if value not in (None, "", 0, False):
            return value
    return ""

def format_date(value):
    if value in ("", None, 0):
        return "—"
    try:
        n = int(value)
        if n > 100000000000:
            n /= 1000
        import datetime
        return datetime.datetime.fromtimestamp(n).strftime("%Y-%m-%d %H:%M:%S")
    except (ValueError, TypeError, OSError, OverflowError):
        return str(value)

class App:
    def __init__(self, root):
        self.root = root
        self.root.title("ColorNote Decoder for Windows")
        self.root.geometry("1050x680")
        self.notes = []
        self.backup_name = ""
        top = ttk.Frame(root, padding=12)
        top.pack(fill="x")
        ttk.Label(top, text="ColorNote Decoder", font=("Segoe UI", 18, "bold")).pack(anchor="w")
        ttk.Label(top, text="Decode a ColorNote backup locally on this computer.").pack(anchor="w", pady=(2, 10))
        row = ttk.Frame(top)
        row.pack(fill="x")
        ttk.Label(row, text="Backup password:").pack(side="left")
        self.password = tk.StringVar(value="0000")
        ttk.Entry(row, textvariable=self.password, show="*", width=24).pack(side="left", padx=8)
        ttk.Button(row, text="Open backup…", command=self.open_backup).pack(side="left")
        ttk.Button(row, text="Export CSV…", command=self.export_csv).pack(side="left", padx=6)
        ttk.Button(row, text="Export TXT…", command=self.export_txt).pack(side="left")
        self.status = tk.StringVar(value="No backup selected")
        ttk.Label(top, textvariable=self.status).pack(anchor="w", pady=(10, 0))
        body = ttk.Panedwindow(root, orient="horizontal")
        body.pack(fill="both", expand=True, padx=12, pady=(0, 12))
        left = ttk.Frame(body)
        right = ttk.Frame(body)
        body.add(left, weight=3)
        body.add(right, weight=2)
        cols = ("title", "colour", "created", "modified", "reminder")
        self.tree = ttk.Treeview(left, columns=cols, show="headings", selectmode="browse")
        headings = {"title":"Title", "colour":"Colour", "created":"Created", "modified":"Modified", "reminder":"Reminder"}
        widths = {"title":190, "colour":75, "created":130, "modified":130, "reminder":145}
        for col in cols:
            self.tree.heading(col, text=headings[col])
            self.tree.column(col, width=widths[col], anchor="w")
        yscroll = ttk.Scrollbar(left, orient="vertical", command=self.tree.yview)
        self.tree.configure(yscrollcommand=yscroll.set)
        self.tree.pack(side="left", fill="both", expand=True)
        yscroll.pack(side="right", fill="y")
        ttk.Label(right, text="Note details", font=("Segoe UI", 11, "bold")).pack(anchor="w")
        self.details = tk.Text(right, wrap="word", font=("Segoe UI", 10))
        self.details.pack(fill="both", expand=True, pady=(6, 0))
        self.tree.bind("<<TreeviewSelect>>", self.show_note)

    def metadata(self, obj):
        colour = first_value(obj, ("color", "colour", "color_id", "note_color", "background_color"))
        reminder = first_value(obj, ("alarm_time", "reminder_time", "remind_time", "alarm_date", "reminder_date", "alarm"))
        reminder_on = first_value(obj, ("alarm_enabled", "reminder_enabled", "has_alarm", "is_alarm"))
        if reminder:
            reminder_text = format_date(reminder)
            if reminder_on is not "":
                reminder_text += " (on)" if reminder_on else ""
        else:
            reminder_text = "—"
        return colour if colour != "" else "—", reminder_text

    def open_backup(self):
        path = filedialog.askopenfilename(title="Choose ColorNote backup", filetypes=[("All files", "*.*")])
        if not path:
            return
        try:
            with open(path, "rb") as f:
                data = f.read()
            self.notes, major, minor, backup_time, active_count = decode_backup(data, self.password.get())
            self.backup_name = os.path.basename(path)
            self.tree.delete(*self.tree.get_children())
            for i, obj in enumerate(self.notes):
                colour, reminder = self.metadata(obj)
                self.tree.insert("", "end", iid=str(i), values=(
                    obj.get("title", "") or "(Untitled)", str(colour),
                    format_date(obj.get("created_date")), format_date(obj.get("modified_date")), reminder
                ))
            self.status.set(f"Recovered {len(self.notes)} note(s) from {self.backup_name}. Backup processed locally.")
            self.details.delete("1.0", "end")
        except Exception as e:
            messagebox.showerror("Could not decode backup", str(e))
            self.status.set("Could not decode backup.")

    def show_note(self, _event=None):
        selection = self.tree.selection()
        if not selection:
            return
        obj = self.notes[int(selection[0])]
        colour, reminder = self.metadata(obj)
        text = (
            f"Title: {obj.get('title', '')}\n"
            f"Colour: {colour}\n"
            f"Created: {format_date(obj.get('created_date'))}\n"
            f"Modified: {format_date(obj.get('modified_date'))}\n"
            f"Reminder: {reminder}\n\n"
            f"{obj.get('note', '')}"
        )
        self.details.delete("1.0", "end")
        self.details.insert("1.0", text)

    def export_csv(self):
        if not self.notes:
            messagebox.showinfo("No notes", "Open a backup first.")
            return
        path = filedialog.asksaveasfilename(defaultextension=".csv", filetypes=[("CSV files", "*.csv")], initialfile="ColorNote-notes.csv")
        if not path:
            return
        with open(path, "w", newline="", encoding="utf-8-sig") as f:
            writer = csv.writer(f)
            writer.writerow(["Title", "Note", "Colour", "Created", "Modified", "Reminder"])
            for obj in self.notes:
                colour, reminder = self.metadata(obj)
                writer.writerow([obj.get("title", ""), obj.get("note", ""), colour,
                    format_date(obj.get("created_date")), format_date(obj.get("modified_date")), reminder])
        self.status.set(f"CSV exported to {path}")

    def export_txt(self):
        if not self.notes:
            messagebox.showinfo("No notes", "Open a backup first.")
            return
        path = filedialog.asksaveasfilename(defaultextension=".txt", filetypes=[("Text files", "*.txt")], initialfile="ColorNote-notes.txt")
        if not path:
            return
        with open(path, "w", encoding="utf-8") as f:
            for obj in self.notes:
                colour, reminder = self.metadata(obj)
                f.write(f"Title: {obj.get('title', '')}\nColour: {colour}\n")
                f.write(f"Created: {format_date(obj.get('created_date'))}\n")
                f.write(f"Modified: {format_date(obj.get('modified_date'))}\n")
                f.write(f"Reminder: {reminder}\n\n{obj.get('note', '')}\n\n{'-'*60}\n\n")
        self.status.set(f"Text exported to {path}")

if __name__ == "__main__":
    root = tk.Tk()
    App(root)
    root.mainloop()
