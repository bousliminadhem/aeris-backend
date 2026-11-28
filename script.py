import os
from pathlib import Path

# Folders to skip (Common for Spring Boot, Maven, Gradle, and IDEs)
SKIP_DIRS = {
    'target',       # Maven build output
    'build',        # Gradle build output
    '.git',         # Git repository
    '.idea',        # IntelliJ IDEA config
    '.vscode',      # VS Code config
    '.mvn',         # Maven wrapper files
    '.gradle',      # Gradle wrapper/cache files
    '.settings',    # Eclipse settings
    'bin',          # Eclipse build output
    'out',          # IntelliJ build output
    'node_modules'  # Frontend dependencies (if any)
}

# Optional: Specific files to skip
SKIP_FILES = {
    '.classpath',
    '.project',
    '.DS_Store'
}

def write_tree(dir_path, file_obj, prefix=""):
    """Recursively traverses the directory and writes the tree structure to a file."""
    path = Path(dir_path)
    
    try:
        # Get directory contents
        items = list(path.iterdir())
    except PermissionError:
        return  # Skip directories without read permissions
        
    # Filter out ignored directories and files
    filtered_items = []
    for item in items:
        if item.is_dir() and item.name in SKIP_DIRS:
            continue
        if item.is_file() and item.name in SKIP_FILES:
            continue
        filtered_items.append(item)
        
    # Sort items: directories first, then files alphabetically
    filtered_items.sort(key=lambda x: (not x.is_dir(), x.name.lower()))
    
    count = len(filtered_items)
    for index, item in enumerate(filtered_items):
        is_last = index == (count - 1)
        connector = "└── " if is_last else "├── "
        
        # Write current item to file
        file_obj.write(f"{prefix}{connector}{item.name}\n")
        
        # If it's a directory, recurse into it
        if item.is_dir():
            extension = "    " if is_last else "│   "
            write_tree(item, file_obj, prefix + extension)

def main():
    # Prompt user for project directory
    project_dir = input("Enter the path to your Spring Boot project: ").strip()
    
    # Strip quotes if dragged and dropped into terminal
    project_dir = project_dir.strip("\"'")
    
    if not os.path.exists(project_dir) or not os.path.isdir(project_dir):
        print(f"Error: The path '{project_dir}' is not a valid directory.")
        return

    output_filename = "spring_boot_structure.txt"
    
    print(f"Scanning directory: {project_dir}")
    print(f"Skipping folders: {', '.join(SKIP_DIRS)}")
    
    # Write to text file using UTF-8 to support tree characters
    with open(output_filename, 'w', encoding='utf-8') as f:
        f.write(f"{Path(project_dir).name}/\n")
        write_tree(project_dir, f)
        
    print(f"Success! Project structure saved to: {os.path.abspath(output_filename)}")

if __name__ == "__main__":
    main()