import type { ReactNode } from "react";
import { Navigate, Route } from "react-router-dom";
import { CatalogEditorTab } from "./CatalogEditorTab";
import { WeightExerciseDetailPage } from "./WeightExerciseDetailPage";
import { EquipmentTab } from "./EquipmentTab";
import { PlannerTab } from "./PlannerTab";
import { ProfileTab } from "./ProfileTab";
import { ProgressTab } from "./ProgressTab";
import { CardioRoutinesTab } from "./CardioRoutinesTab";
import { RoutinesLayout } from "./RoutinesLayout";
import { StretchRoutinesTab } from "./StretchRoutinesTab";
import { WeightRoutinesTab } from "./WeightRoutinesTab";
import { WorkoutsLibraryPage } from "./WorkoutsLibraryPage";
import { NewWorkoutRedirect, WorkoutEditorPage } from "./WorkoutEditorPage";

/** Every page of the app, inside `frame`. Media and settings differ between the two servers. */
export const appRoutes = (frame: ReactNode, media: ReactNode, settings: ReactNode, more: ReactNode = null) => (
  <Route path="/app" element={frame}>
    <Route index element={<Navigate to="workouts" replace />} />
    <Route path="routines" element={<RoutinesLayout />}>
      <Route index element={<Navigate to="weight" replace />} />
      <Route path="weight" element={<WeightRoutinesTab />} />
      <Route path="stretch" element={<StretchRoutinesTab />} />
      <Route path="cardio" element={<CardioRoutinesTab />} />
    </Route>
    <Route path="exercises" element={<CatalogEditorTab />} />
    <Route path="exercises/weight/:exerciseId" element={<WeightExerciseDetailPage />} />
    {/* Old address from before the sidebar; kept so bookmarks still work. */}
    <Route path="catalog" element={<Navigate to="/app/exercises" replace />} />
    <Route path="equipment" element={<EquipmentTab />} />
    <Route path="media" element={media} />
    <Route path="planner" element={<PlannerTab />} />
    <Route path="profile" element={<ProfileTab />} />
    <Route path="progress" element={<ProgressTab />} />
    <Route path="workouts" element={<WorkoutsLibraryPage />} />
    <Route path="workouts/new" element={<NewWorkoutRedirect />} />
    <Route path="workouts/:workoutId/edit" element={<WorkoutEditorPage />} />
    <Route path="settings" element={settings} />
    {more}
  </Route>
);
