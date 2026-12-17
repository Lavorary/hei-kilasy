package hei.school.exercise;

import java.time.LocalDate;

public class Exercise {

    private final Long id;
    private final Long teacherId;
    private final String title;
    private final String description;
    private final double maxPoints;
    private final LocalDate deadline;
    private final Integer durationMinutes;

    public Exercise(Long id, Long teacherId, String title, String description, double maxPoints, LocalDate deadline, Integer durationMinutes) {
        this.id = id;
        this.teacherId = teacherId;
        this.title = title;
        this.description = description;
        this.maxPoints = maxPoints;
        this.deadline = deadline;
        this.durationMinutes = durationMinutes;
    }

    public Long getId() {
        return id;
    }

    public Long getTeacherId() {
        return teacherId;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public double getMaxPoints() {
        return maxPoints;
    }

    public LocalDate getDeadline() {
        return deadline;
    }

    public Integer getDurationMinutes() {
        return durationMinutes;
    }
}
