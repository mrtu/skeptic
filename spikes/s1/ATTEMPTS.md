# S1 Attempts Log

## Problem
Getting `IllegalStateException: invalid environment settings` from `ASTParser.getClasspath():263` when calling `parser.createASTs()`.

## What I've tried

### Attempt 1: setEnvironment with empty sourcepath
```java
parser.setEnvironment(classpath, new String[0], null, true);
```
Result: "invalid environment settings"

### Attempt 2: setEnvironment with source root directory
```java
parser.setEnvironment(classpath, new String[] { sourceRoot.toString() }, null, true);
```
Result: "invalid environment settings"

### Attempt 3: setEnvironment with source root and matching encodings
```java
parser.setEnvironment(classpath, new String[] { sourceRoot.toString() }, new String[] { "UTF-8" }, true);
```
Result: "invalid environment settings"

### Attempt 4: No setEnvironment at all
```java
// Don't call setEnvironment
parser.createASTs(...);
```
Result: "no environment is specified"

### Attempt 5: setEnvironment with null sourcepath
```java
parser.setEnvironment(classpath, null, null, true);
```
Result: "invalid environment settings"

### Attempt 6: Different order of operations
Tried calling setEnvironment before/after setResolveBindings, setCompilerOptions, etc.
Result: "invalid environment settings"

## Validation checks

- All 424 classpath jars exist and are regular files
- Source root directory exists and is a directory
- File count (1,861) matches `git ls-files '*.java' | wc -l`

## Need help with

What are the correct parameters to pass to `setEnvironment()` for standalone batch binding when:
- Sources don't follow conventional src/main/java structure
- Packages (io.netspring.*) don't match directory layout
- Need to bind all 1,861 files in one batch

Is there a working example of standalone JDT batch binding I can reference?
