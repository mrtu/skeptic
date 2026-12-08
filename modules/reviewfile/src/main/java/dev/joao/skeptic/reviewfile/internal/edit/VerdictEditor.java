package dev.joao.skeptic.reviewfile.internal.edit;

import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Sets the verdict in the metadata row and the {@code Verdict} section together, so the two never disagree. */
public final class VerdictEditor {

    // The blank lines after the heading, the text, and the line ends after it
    private static final Pattern BODY = Pattern.compile("^((?:[ \\t]*\\n)*)(.*?)(\\n*)$", Pattern.DOTALL);

    private VerdictEditor() {}

    public static EditResult<ReviewFile> set(ReviewFile file, Verdict verdict, String justification) {
        var problem = Blocks.singleLineProblem("the justification", justification);
        if (problem.isPresent()) {
            return EditResult.rejected(problem.get());
        }
        List<Block> blocks = new ArrayList<>(file.blocks());
        List<Integer> sections = IntStream.range(0, blocks.size())
                .filter(i -> Blocks.isVerdict(blocks.get(i)))
                .boxed()
                .toList();
        if (sections.isEmpty()) {
            return EditResult.rejected("the file has no Verdict section");
        }
        if (sections.size() > 1) {
            return EditResult.rejected("the file has " + sections.size() + " Verdict sections");
        }
        EditResult<ReviewFile> withRow = MetadataEditor.setRow(file, "Verdict", verdict.label());
        if (!(withRow instanceof EditResult.Applied<ReviewFile>(ReviewFile rowSet))) {
            return withRow;
        }

        int index = sections.getFirst();
        SectionBlock section = (SectionBlock) blocks.get(index);
        Matcher m = BODY.matcher(section.body());
        String leading = m.matches() ? m.group(1) : "\n";
        String ending = m.matches() && !m.group(3).isEmpty() ? m.group(3) : "\n";
        String body = leading + "**" + verdict.label() + ".** " + justification.strip() + ending;
        List<Block> edited = new ArrayList<>(rowSet.blocks());
        edited.set(index, Blocks.reparse(section.heading() + body, SectionBlock.class));
        return EditResult.applied(new ReviewFile(edited));
    }
}
